package com.aivle.project.finance.api;

import com.aivle.project.storage.api.FileMetadata;
import java.util.Optional;

/** 사용자별 지시문이 없는 일반 보고서만 공유한다. */
public interface GeneralReportRequests {
    String submit(Long companyId, Integer year, Integer quarter);
    Optional<FileMetadata> generateNow(Long companyId, Integer year, Integer quarter);
    Optional<AiReportStatusResponse> status(Long companyId, String id);
    Optional<FileMetadata> result(Long companyId, String id);
}
