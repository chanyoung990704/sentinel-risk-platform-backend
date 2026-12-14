package com.aivle.project.aiintegration.api;

import java.util.Optional;
import java.util.concurrent.CompletionStage;

/** 도메인의 공개 업무 계약. 저장소 구현은 모듈 내부에 둔다. */
public interface AiJobs {
	/** 전송 전 로컬 실행을 선택할 수 있을 때만 empty. 전송 시도 후에는 완료 신호를 확인한다. */
	Optional<CompletionStage<Void>> dispatchReport(String requestId, Long companyId, Integer year, Integer quarter);
	boolean dispatchCommentWarmup(String requestId, Long companyId, String period);
}
