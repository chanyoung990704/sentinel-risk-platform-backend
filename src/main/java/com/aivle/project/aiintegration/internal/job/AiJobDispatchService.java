package com.aivle.project.aiintegration.internal.job;

import java.util.Optional;
import java.util.concurrent.CompletionStage;
import com.aivle.project.aiintegration.api.AiJobMessage;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;

/**
 * AI 장시간 작업 Kafka 디스패처.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AiJobDispatchService implements com.aivle.project.aiintegration.api.AiJobs {

	@Value("${app.ai.job.kafka-enabled:false}")
	private boolean kafkaEnabled;

	@Value("${app.ai.job.request-topic:ai-job-request}")
	private String requestTopic;

	private final ObjectMapper objectMapper;
	private final ObjectProvider<KafkaTemplate<String, String>> kafkaTemplateProvider;

	public Optional<CompletionStage<Void>> dispatchReport(String requestId, Long companyId, Integer year, Integer quarter) {
		return dispatch(AiJobMessage.forReport(requestId, companyId, year, quarter));
	}

	public boolean dispatchCommentWarmup(String requestId, Long companyId, String period) {
		return dispatch(AiJobMessage.forCommentWarmup(requestId, companyId, period)).isPresent();
	}

	private Optional<CompletionStage<Void>> dispatch(AiJobMessage message) {
		if (!kafkaEnabled) {
			return Optional.empty();
		}
		KafkaTemplate<String, String> kafkaTemplate = kafkaTemplateProvider.getIfAvailable();
		if (kafkaTemplate == null) {
			log.warn("KafkaTemplate bean missing. Skip ai job dispatch: type={}, requestId={}", message.type(), message.requestId());
			return Optional.empty();
		}
		try {
			String payload = objectMapper.writeValueAsString(message);
			var sent = kafkaTemplate.send(requestTopic, message.requestId(), payload);
			return Optional.of(sent.<Void>thenApply(result -> null).whenComplete((ignored, error) -> {
				if (error != null) {
					log.error("Kafka 전송 확인 실패 type={}, requestId={}", message.type(), message.requestId(), error);
				}
			}));
		} catch (RuntimeException failure) {
			log.error("Kafka 전송 시작 실패 type={}, requestId={}", message.type(), message.requestId(), failure);
			if (message.type() != com.aivle.project.aiintegration.api.AiJobType.AI_REPORT) throw failure;
			return Optional.of(java.util.concurrent.CompletableFuture.failedFuture(failure));
		} catch (JsonProcessingException e) {
			log.error("Failed to serialize AI job message: type={}, requestId={}", message.type(), message.requestId(), e);
			return Optional.empty();
		}
	}
}
