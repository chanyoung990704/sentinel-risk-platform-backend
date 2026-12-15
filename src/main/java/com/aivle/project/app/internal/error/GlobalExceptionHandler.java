package com.aivle.project.app.internal.error;
import com.aivle.project.aiintegration.api.ExternalAiUnavailableException;
import com.aivle.project.foundation.api.error.CommonErrorCode;
import com.aivle.project.foundation.api.error.CommonException;
import com.aivle.project.foundation.api.error.ErrorCode;
import com.aivle.project.foundation.api.error.ErrorResponse;
import com.aivle.project.foundation.api.error.FieldErrorResponse;

import com.aivle.project.identity.api.AuthException;
import com.aivle.project.foundation.api.dto.ApiResponse;
import com.aivle.project.storage.api.FileException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolationException;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.BindException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/**
 * 전역 예외 처리 핸들러.
 */
@Slf4j
@RestControllerAdvice
@RequiredArgsConstructor
public class GlobalExceptionHandler {

	private final Clock clock = Clock.systemUTC();

	@ExceptionHandler(AuthException.class)
	public ResponseEntity<ApiResponse<Void>> handleAuthException(AuthException ex, HttpServletRequest request) {
		return buildResponse(ex.getErrorCode(), request.getRequestURI());
	}

	@ExceptionHandler(CommonException.class)
	public ResponseEntity<ApiResponse<Void>> handleCommonException(CommonException ex, HttpServletRequest request) {
		return buildResponse(ex.getErrorCode(), request.getRequestURI());
	}

	@ExceptionHandler({io.github.resilience4j.circuitbreaker.CallNotPermittedException.class,
		io.github.resilience4j.bulkhead.BulkheadFullException.class})
	public ResponseEntity<ApiResponse<Void>> handleCapacityLimit(HttpServletRequest request) {
		return buildResponse(CommonErrorCode.COMMON_503, request.getRequestURI());
	}

	@ExceptionHandler(ExternalAiUnavailableException.class)
	public ResponseEntity<ApiResponse<Void>> handleExternalAiUnavailable(
		ExternalAiUnavailableException ex,
		HttpServletRequest request
	) {
		log.warn("External AI unavailable: reasonCode={}, path={}", ex.getReasonCode(), request.getRequestURI());
		return buildResponse(ex.getErrorCode(), request.getRequestURI());
	}

	@ExceptionHandler(FileException.class)
	public ResponseEntity<ApiResponse<Void>> handleFileException(FileException ex, HttpServletRequest request) {
		return buildResponse(ex.getErrorCode(), request.getRequestURI());
	}

	@ExceptionHandler(MethodArgumentNotValidException.class)
	public ResponseEntity<ApiResponse<Void>> handleMethodArgumentNotValid(
		MethodArgumentNotValidException ex,
		HttpServletRequest request
	) {
		List<FieldErrorResponse> errors = ex.getBindingResult().getFieldErrors().stream()
			.map(error -> new FieldErrorResponse(error.getField(), error.getDefaultMessage()))
			.toList();
		return buildResponse(CommonErrorCode.COMMON_400_VALIDATION, request.getRequestURI(), errors);
	}

	@ExceptionHandler(BindException.class)
	public ResponseEntity<ApiResponse<Void>> handleBindException(BindException ex, HttpServletRequest request) {
		List<FieldErrorResponse> errors = ex.getBindingResult().getFieldErrors().stream()
			.map(error -> new FieldErrorResponse(error.getField(), error.getDefaultMessage()))
			.toList();
		return buildResponse(CommonErrorCode.COMMON_400_VALIDATION, request.getRequestURI(), errors);
	}

	@ExceptionHandler(ConstraintViolationException.class)
	public ResponseEntity<ApiResponse<Void>> handleConstraintViolation(
		ConstraintViolationException ex,
		HttpServletRequest request
	) {
		List<FieldErrorResponse> errors = ex.getConstraintViolations().stream()
			.map(violation -> new FieldErrorResponse(violation.getPropertyPath().toString(), violation.getMessage()))
			.toList();
		return buildResponse(CommonErrorCode.COMMON_400_VALIDATION, request.getRequestURI(), errors);
	}

	@ExceptionHandler({
		IllegalArgumentException.class,
		MethodArgumentTypeMismatchException.class,
		MissingServletRequestParameterException.class,
		org.springframework.web.bind.MissingRequestHeaderException.class,
		HttpMessageNotReadableException.class
	})
	public ResponseEntity<ApiResponse<Void>> handleBadRequest(Exception ex, HttpServletRequest request) {
		return buildResponse(CommonErrorCode.COMMON_400, request.getRequestURI());
	}

	@ExceptionHandler(org.springframework.web.servlet.resource.NoResourceFoundException.class)
	public ResponseEntity<ApiResponse<Void>> handleNoResource(Exception ex,HttpServletRequest request) {
		return buildResponse(CommonErrorCode.COMMON_404,request.getRequestURI());
	}

	@ExceptionHandler(Exception.class)
	public ResponseEntity<ApiResponse<Void>> handleUnexpected(Exception ex, HttpServletRequest request) {
		log.error("Unexpected exception occurred: ", ex);
		return buildResponse(CommonErrorCode.COMMON_500, request.getRequestURI());
	}

	private ResponseEntity<ApiResponse<Void>> buildResponse(ErrorCode code, String path) {
		String timestamp = OffsetDateTime.now(clock).toString();
		ErrorResponse errorResponse = ErrorResponse.of(code, path, timestamp);
		return ResponseEntity.status(code.getStatus()).body(ApiResponse.fail(errorResponse));
	}

	private ResponseEntity<ApiResponse<Void>> buildResponse(
		ErrorCode code,
		String path,
		List<FieldErrorResponse> errors
	) {
		String timestamp = OffsetDateTime.now(clock).toString();
		ErrorResponse errorResponse = ErrorResponse.of(code, path, timestamp, errors);
		return ResponseEntity.status(code.getStatus()).body(ApiResponse.fail(errorResponse));
	}
}
