package com.aivle.project.finance.internal.company.service;

import com.aivle.project.finance.api.AiReportStatusResponse;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import com.aivle.project.finance.api.YearQuarter;
import org.springframework.core.task.TaskRejectedException;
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
	private static final Duration TTL = Duration.ofHours(1);
	private static final Duration FAILURE_TTL = Duration.ofMinutes(10);

	private final StringRedisTemplate redisTemplate;
	private final ObjectMapper objectMapper;

	private static final String ACTIVE = "ai:report:active:";
	private static final String SCOPE = "ai:report:scope:";
	private static final String LEASE_SECONDS = "120";

	public record Claim(String id, boolean owner, String activeKey) {}

	// 제출이 거절될 수 있으므로 실행기가 수락할 때까지 '~'로 표시한다.
	private static final DefaultRedisScript<String> CLAIM = new DefaultRedisScript<>("""
		local active = redis.call('get', KEYS[1])
		if active then return active end
		redis.call('setex', KEYS[2], ARGV[3], ARGV[2])
		redis.call('setex', KEYS[3], ARGV[4], KEYS[1])
		redis.call('setex', KEYS[1], ARGV[3], '~' .. ARGV[1])
		return ARGV[1]
		""", String.class);

	private static final DefaultRedisScript<Long> SUBMITTED = new DefaultRedisScript<>("""
		if redis.call('get', KEYS[1]) == '~' .. ARGV[1] then
		    redis.call('set', KEYS[1], ARGV[1], 'KEEPTTL')
		    return 1
		end
		return 0
		""", Long.class);

	public Claim claim(Long companyId, YearQuarter period) {
		String key = ACTIVE + companyId + ":" + period.year() + ":" + period.quarter();
		String id = UUID.randomUUID().toString();
		String pending = serialize(AiReportStatusResponse.pending(id));
		long deadline = System.nanoTime() + Duration.ofSeconds(1).toNanos();
		do {
			String active = redisTemplate.execute(CLAIM, List.of(key, KEY_PREFIX + id, SCOPE + id),
				id, pending, LEASE_SECONDS, String.valueOf(TTL.toSeconds()));
			if (active != null && !active.startsWith("~")) {
				return new Claim(active, id.equals(active), key);
			}
			try {
				Thread.sleep(15);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				break;
			}
		} while (System.nanoTime() < deadline);
		throw new TaskRejectedException("보고서 접수 확인 시간 초과");
	}

	public void submitted(Claim claim) {
		redisTemplate.execute(SUBMITTED, List.of(claim.activeKey()), claim.id());
	}

	public Optional<AiReportStatusResponse> forCompany(Long companyId, String id) {
		String key = redisTemplate.opsForValue().get(SCOPE + id);
		if (key == null || !key.startsWith(ACTIVE + companyId + ":")) return Optional.empty();
		return getStatus(id);
	}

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

	public boolean updateProcessing(String requestId) {
		AiReportStatusResponse status = AiReportStatusResponse.processing(requestId);
		if (saveStatus(requestId, status)) {
			log.info("Request {} processing", requestId);
			return true;
		}
		return false;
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
		local ttl = ARGV[3]
		local key = redis.call('get', KEYS[2])
		if key then
		    local owner = redis.call('get', key)
		    local matches = owner == ARGV[5] or owner == '~' .. ARGV[5]
		    if ARGV[2] == 'PROCESSING' then
		        if not matches then return 0 end
		        ttl = ARGV[6]
		        redis.call('setex', key, ttl, ARGV[5])
		    elseif matches then
		        redis.call('del', key)
		    end
		    redis.call('expire', KEYS[2], ARGV[3])
		end
		redis.call('setex', KEYS[1], ttl, ARGV[1])
		return 1
		""", Long.class);

	private boolean saveStatus(String requestId, AiReportStatusResponse status) {
		return saveStatus(requestId, status, false);
	}

	private boolean saveStatus(String requestId, AiReportStatusResponse status, boolean pendingOnly) {
		return Long.valueOf(1L).equals(redisTemplate.execute(UPDATE_STATUS,
			List.of(KEY_PREFIX + requestId, SCOPE + requestId), serialize(status), status.status(),
			String.valueOf(("FAILED".equals(status.status()) ? FAILURE_TTL : TTL).toSeconds()), Boolean.toString(pendingOnly), requestId, LEASE_SECONDS));
	}

	private String serialize(AiReportStatusResponse status) {
		try {
			return objectMapper.writeValueAsString(status);
		} catch (JsonProcessingException e) {
			throw new IllegalStateException("보고서 상태 직렬화 실패", e);
		}
	}
}
