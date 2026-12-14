package com.aivle.project.finance.api;

/**
 * 연도-분기 값 객체.
 */
public record YearQuarter(int year, int quarter) {

	/** 선택 입력의 기본값은 호출자가 결정한다. 좁은 DB 타입으로 변환하기 전에 검사한다. */
	public static void validateOptional(Integer year, Integer quarter) {
		if (year != null && (year < 1000 || year > 9999)) {
			throw new IllegalArgumentException("연도는 네 자리여야 합니다.");
		}
		if (quarter != null && (quarter < 1 || quarter > 4)) {
			throw new IllegalArgumentException("분기는 1~4만 가능합니다.");
		}
	}

	public int toQuarterKey() {
		return year * 10 + quarter;
	}
}
