package com.aivle.project.finance.internal.company.service;

import com.aivle.project.finance.api.AiReportStatusResponse;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

/**
 * AI 리포트 요청 상태 관리 서비스.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AiReportRequestStatusService implements com.aivle.project.finance.api.LegacyReportStatuses {

	private static final String KEY_PREFIX = "ai:report:request:";
	private static final Duration TTL = Duration.ofHours(24);

	private final StringRedisTemplate redisTemplate;
	private final ObjectMapper objectMapper;

	public void createPending(String requestId, String companyCode, Integer year, Integer quarter) {
		AiReportStatusResponse status = AiReportStatusResponse.pending(requestId);
		if (saveStatus(requestId, status)) {
			log.info("Created pending request: {} for company: {} ({}/{})", requestId, companyCode, year, quarter);
		}
	}

	@Override
	public void failIfPending(String requestId) {
		saveStatus(requestId, AiReportStatusResponse.failed(requestId, "보고서 전송을 확인하지 못했습니다."), true);
	}

	public void updateProcessing(String requestId) {
		AiReportStatusResponse status = AiReportStatusResponse.processing(requestId);
		if (saveStatus(requestId, status)) {
			log.info("Request {} processing", requestId);
		}
	}

	public void updateCompleted(String requestId, String fileId, String downloadUrl) {
		AiReportStatusResponse status = AiReportStatusResponse.completed(requestId, fileId, downloadUrl);
		if (saveStatus(requestId, status)) {
			log.info("Request {} completed: fileId={}", requestId, fileId);
		}
	}

	public void updateFailed(String requestId, String errorMessage) {
		AiReportStatusResponse status = AiReportStatusResponse.failed(requestId, errorMessage);
		if (saveStatus(requestId, status)) {
			log.warn("Request {} failed: {}", requestId, errorMessage);
		}
	}

	public Optional<AiReportStatusResponse> getStatus(String requestId) {
		String json = redisTemplate.opsForValue().get(KEY_PREFIX + requestId);
		if (json == null) {
			return Optional.empty();
		}
		try {
			return Optional.of(objectMapper.readValue(json, AiReportStatusResponse.class));
		} catch (JsonProcessingException e) {
			log.error("Failed to parse status for request: {}", requestId, e);
			return Optional.empty();
		}
	}

	// 완료 파일을 우선한다. 뒤늦은 실패는 무시하고 실패 뒤 실제 완료는 허용한다.
	private static final DefaultRedisScript<Long> UPDATE_STATUS = new DefaultRedisScript<>("""
		local current = redis.call('get', KEYS[1])
		local state = current and cjson.decode(current).status
		if ARGV[4] == 'true' and state ~= 'PENDING' then
		    return 0
		end
		if current then
		    if state == 'COMPLETED' or (state == 'FAILED' and ARGV[2] ~= 'COMPLETED') then
		        return 0
		    end
		    if state == 'PROCESSING' and ARGV[2] == 'PENDING' then
		        return 0
		    end
		end
		redis.call('setex', KEYS[1], ARGV[3], ARGV[1])
		return 1
		""", Long.class);

	private boolean saveStatus(String requestId, AiReportStatusResponse status) {
		return saveStatus(requestId, status, false);
	}

	private boolean saveStatus(String requestId, AiReportStatusResponse status, boolean pendingOnly) {
		try {
			String json = objectMapper.writeValueAsString(status);
			return Long.valueOf(1L).equals(redisTemplate.execute(UPDATE_STATUS,
				java.util.List.of(KEY_PREFIX + requestId), json, status.status(),
				String.valueOf(TTL.getSeconds()), Boolean.toString(pendingOnly)));
		} catch (JsonProcessingException e) {
			throw new IllegalStateException("보고서 상태 직렬화 실패", e);
		}
	}
}