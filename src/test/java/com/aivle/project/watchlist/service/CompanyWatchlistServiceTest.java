package com.aivle.project.watchlist.internal.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.aivle.project.app.internal.common.config.QuerydslConfig;
import com.aivle.project.finance.internal.company.entity.CompaniesEntity;
import com.aivle.project.finance.internal.company.repository.CompaniesRepository;
import com.aivle.project.finance.internal.company.service.CompanyInfoService;
import com.aivle.project.finance.api.MetricValueType;
import com.aivle.project.foundation.api.error.CommonException;
import com.aivle.project.finance.internal.metric.entity.MetricsEntity;
import com.aivle.project.finance.internal.metric.repository.MetricsRepository;
import com.aivle.project.finance.internal.metricaverage.repository.MetricAverageRepository;
import com.aivle.project.finance.internal.quarter.entity.QuartersEntity;
import com.aivle.project.finance.internal.quarter.repository.QuartersRepository;
import com.aivle.project.finance.internal.report.entity.CompanyReportMetricValuesEntity;
import com.aivle.project.finance.internal.report.entity.CompanyReportVersionsEntity;
import com.aivle.project.finance.internal.report.entity.CompanyReportsEntity;
import com.aivle.project.finance.internal.report.repository.CompanyReportMetricValuesRepository;
import com.aivle.project.finance.internal.report.repository.CompanyReportVersionsRepository;
import com.aivle.project.finance.internal.report.repository.CompanyReportsRepository;
import com.aivle.project.finance.api.RiskLevel;
import com.aivle.project.finance.internal.risk.entity.RiskScoreSummaryEntity;
import com.aivle.project.finance.internal.risk.repository.RiskScoreSummaryRepository;
import com.aivle.project.identity.internal.user.entity.RoleEntity;
import com.aivle.project.identity.api.RoleName;
import com.aivle.project.identity.internal.user.entity.UserEntity;
import com.aivle.project.identity.internal.user.entity.UserRoleEntity;
import com.aivle.project.identity.api.UserStatus;
import com.aivle.project.identity.internal.user.repository.RoleRepository;
import com.aivle.project.identity.internal.user.repository.UserRepository;
import com.aivle.project.identity.internal.user.repository.UserRoleRepository;
import com.aivle.project.watchlist.api.WatchlistDashboardResponse;
import com.aivle.project.watchlist.api.WatchlistMetricAveragesResponse;
import com.aivle.project.watchlist.api.WatchlistMetricValuesResponse;
import com.aivle.project.watchlist.api.WatchlistErrorCode;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

@DataJpaTest
@com.aivle.project.common.config.EnableJpaReadAdapters
@ActiveProfiles("test")
@Import({QuerydslConfig.class, CompanyWatchlistService.class})
class CompanyWatchlistServiceTest {
	@Autowired CompanyWatchlistService service;
	@Autowired UserRepository userRepository;
	@Autowired RoleRepository roleRepository;
	@Autowired UserRoleRepository userRoleRepository;
	@Autowired CompaniesRepository companiesRepository;
	@Autowired QuartersRepository quartersRepository;
	@Autowired CompanyReportsRepository companyReportsRepository;
	@Autowired CompanyReportVersionsRepository companyReportVersionsRepository;
	@Autowired CompanyReportMetricValuesRepository metricValuesRepository;
	@Autowired MetricsRepository metricsRepository;
	@Autowired RiskScoreSummaryRepository riskScoreSummaryRepository;
	@MockBean com.aivle.project.finance.api.CompanyInformationBatches companyInfoService;

	@Test
	void rejectsAliasedPeriodBeforeWatchlistLookup() {
		// given
		int overflowingYear = 2024 + 65536;
		int overflowingQuarter = 1 + 256;

		// when & then
		assertThatThrownBy(() -> service.getWatchlistMetricValuesByQuarter(1L, 2024, overflowingQuarter))
			.isInstanceOf(IllegalArgumentException.class).hasMessageContaining("1~4");
		assertThatThrownBy(() -> service.getWatchlistMetricValuesByQuarterRange(1L, 2024, 1, overflowingYear, 4))
			.isInstanceOf(IllegalArgumentException.class).hasMessageContaining("네 자리");
	}

	@Test
	@DisplayName("사용자의 워치리스트 기업 목록을 조회한다")
	void getWatchlist_shouldReturnList() {
		// given
		UserEntity user = userRepository.save(UserEntity.create("list@test.com", "pw", "list", null, UserStatus.ACTIVE));
		RoleEntity role = roleRepository.findByName(RoleName.ROLE_USER).orElseThrow();
		userRoleRepository.save(new UserRoleEntity(user, role));

		CompaniesEntity companyA = companiesRepository.save(CompaniesEntity.create("00000001", "기업A", "A", "000001", LocalDate.now()));
		CompaniesEntity companyB = companiesRepository.save(CompaniesEntity.create("00000002", "기업B", "B", "000002", LocalDate.now()));

		service.addWatchlist(user.getId(), companyA.getId(), "메모A");
		service.addWatchlist(user.getId(), companyB.getId(), "메모B");

		// when
		com.aivle.project.watchlist.api.WatchlistResponse response = service.getWatchlist(user.getId());

		// then
		assertThat(response.items()).hasSize(2);
		assertThat(response.items()).extracting("corpName")
			.containsExactlyInAnyOrder("기업A", "기업B");
		assertThat(response.items()).extracting("note")
			.containsExactlyInAnyOrder("메모A", "메모B");
	}

	@Test
	@DisplayName("동일 기업을 중복 저장하면 CONFLICT 예외를 반환한다")
	void addWatchlistThrowsWhenDuplicate() {
		// given
		UserEntity user = userRepository.save(UserEntity.create("dup@test.com", "pw", "dup", null, UserStatus.ACTIVE));
		RoleEntity role = roleRepository.findByName(RoleName.ROLE_USER).orElseThrow();
		userRoleRepository.save(new UserRoleEntity(user, role));
		CompaniesEntity company = companiesRepository.save(CompaniesEntity.create("00000078", "중복기업", "DUP", "778888", LocalDate.now()));
		service.addWatchlist(user.getId(), company.getId(), "first");

		// when & then
		assertThatThrownBy(() -> service.addWatchlist(user.getId(), company.getId(), "second"))
			.isInstanceOf(CommonException.class)
			.extracting(ex -> ((CommonException) ex).getErrorCode())
			.isEqualTo(WatchlistErrorCode.WATCHLIST_DUPLICATE);
	}

	@Test
	@DisplayName("소프트 삭제된 워치리스트는 재등록 시 복구된다")
	void addWatchlistRestoresSoftDeleted() {
		// given
		UserEntity user = userRepository.save(UserEntity.create("restore@test.com", "pw", "restore", null, UserStatus.ACTIVE));
		RoleEntity role = roleRepository.findByName(RoleName.ROLE_USER).orElseThrow();
		userRoleRepository.save(new UserRoleEntity(user, role));
		CompaniesEntity company = companiesRepository.save(CompaniesEntity.create("00000079", "복구기업", "RST", "779999", LocalDate.now()));
		service.addWatchlist(user.getId(), company.getId(), "first");
		service.removeWatchlist(user.getId(), company.getId());

		// when
		service.addWatchlist(user.getId(), company.getId(), "second");

		// then
		com.aivle.project.watchlist.api.WatchlistResponse response = service.getWatchlist(user.getId());
		assertThat(response.items()).hasSize(1);
		assertThat(response.items().get(0).note()).isEqualTo("second");
	}

	@Test
	@DisplayName("watchlist 대시보드는 최신 버전 ACTUAL 비위험 지표만 조회한다")
	void dashboardFiltersCorrectly() {
		// given
		UserEntity user = userRepository.save(UserEntity.create("w@test.com", "pw", "w", null, UserStatus.ACTIVE));
		RoleEntity role = roleRepository.findByName(RoleName.ROLE_USER).orElseThrow();
		userRoleRepository.save(new UserRoleEntity(user, role));
		CompaniesEntity company = companiesRepository.save(CompaniesEntity.create("00000077", "기업", "C", "777777", LocalDate.now()));
		service.addWatchlist(user.getId(), company.getId(), "note");

		QuartersEntity q = quartersRepository.save(QuartersEntity.create(2024, 2, 20242, LocalDate.of(2024,4,1), LocalDate.of(2024,6,30)));
		CompanyReportsEntity report = companyReportsRepository.save(CompanyReportsEntity.create(company, q, null));
		CompanyReportVersionsEntity v1 = companyReportVersionsRepository.save(CompanyReportVersionsEntity.create(report, 1, LocalDateTime.now().minusDays(1), true, null));
		CompanyReportVersionsEntity v2 = companyReportVersionsRepository.save(CompanyReportVersionsEntity.create(report, 2, LocalDateTime.now(), true, null));
		MetricsEntity roe = metricsRepository.findByMetricCode("ROE").orElseThrow();
		MetricsEntity roa = metricsRepository.findByMetricCode("ROA").orElseThrow();
		roa.getClass();
		metricValuesRepository.save(CompanyReportMetricValuesEntity.create(v1, roe, q, new BigDecimal("10"), MetricValueType.ACTUAL));
		metricValuesRepository.save(CompanyReportMetricValuesEntity.create(v2, roe, q, new BigDecimal("20"), MetricValueType.ACTUAL));
		metricValuesRepository.save(CompanyReportMetricValuesEntity.create(v2, roe, q, new BigDecimal("50"), MetricValueType.PREDICTED));
		riskScoreSummaryRepository.save(RiskScoreSummaryEntity.create(company, q, v2, new BigDecimal("70"), RiskLevel.DANGER, 2, new BigDecimal("70"), LocalDateTime.now()));

		// when
		WatchlistDashboardResponse response = service.getDashboard(user.getId(), 2024, 2, null, null);

		// then
		assertThat(response.metrics()).hasSize(1);
		assertThat(response.metrics().get(0).metricValue()).isEqualByComparingTo("20.0000");
		assertThat(response.risks()).hasSize(1);
		assertThat(response.risks().get(0).riskLevel()).isEqualTo(RiskLevel.DANGER);
	}

	@Test
	@DisplayName("watchlist 지표 평균은 비위험 ACTUAL 최신 발행 버전 기준으로 계산한다")
	void metricAveragesFiltersCorrectly() {
		// given
		UserEntity user = userRepository.save(UserEntity.create("avg@test.com", "pw", "avg", null, UserStatus.ACTIVE));
		RoleEntity role = roleRepository.findByName(RoleName.ROLE_USER).orElseThrow();
		userRoleRepository.save(new UserRoleEntity(user, role));

		CompaniesEntity companyA = companiesRepository.save(CompaniesEntity.create("00000011", "기업A", "A", "111111", LocalDate.now()));
		CompaniesEntity companyB = companiesRepository.save(CompaniesEntity.create("00000022", "기업B", "B", "222222", LocalDate.now()));
		service.addWatchlist(user.getId(), companyA.getId(), "A");
		service.addWatchlist(user.getId(), companyB.getId(), "B");

		QuartersEntity q = quartersRepository.save(QuartersEntity.create(2025, 3, 20253, LocalDate.of(2025, 7, 1), LocalDate.of(2025, 9, 30)));
		CompanyReportsEntity reportA = companyReportsRepository.save(CompanyReportsEntity.create(companyA, q, null));
		CompanyReportsEntity reportB = companyReportsRepository.save(CompanyReportsEntity.create(companyB, q, null));
		CompanyReportVersionsEntity aV1 = companyReportVersionsRepository.save(CompanyReportVersionsEntity.create(reportA, 1, LocalDateTime.now().minusDays(1), true, null));
		CompanyReportVersionsEntity aV2 = companyReportVersionsRepository.save(CompanyReportVersionsEntity.create(reportA, 2, LocalDateTime.now(), true, null));
		CompanyReportVersionsEntity bV1 = companyReportVersionsRepository.save(CompanyReportVersionsEntity.create(reportB, 1, LocalDateTime.now(), true, null));

		MetricsEntity roe = metricsRepository.findByMetricCode("ROE").orElseThrow();
		MetricsEntity riskMetric = metricsRepository.findByMetricCode("ROA").orElseThrow();
		metricValuesRepository.save(CompanyReportMetricValuesEntity.create(aV1, roe, q, new BigDecimal("10"), MetricValueType.ACTUAL));
		metricValuesRepository.save(CompanyReportMetricValuesEntity.create(aV2, roe, q, new BigDecimal("20"), MetricValueType.ACTUAL));
		metricValuesRepository.save(CompanyReportMetricValuesEntity.create(bV1, roe, q, new BigDecimal("40"), MetricValueType.ACTUAL));
		metricValuesRepository.save(CompanyReportMetricValuesEntity.create(bV1, roe, q, new BigDecimal("90"), MetricValueType.PREDICTED));
		riskMetric.getClass();

		// when
		WatchlistMetricAveragesResponse response = service.getWatchlistMetricAverages(user.getId(), 2025, 3, null);

		// then
		assertThat(response.metrics()).hasSize(1);
		assertThat(response.metrics().get(0).metricCode()).isEqualTo("ROE");
		assertThat(response.metrics().get(0).avgValue()).isEqualByComparingTo("30.0000");
		assertThat(response.metrics().get(0).sampleCompanyCount()).isEqualTo(2L);
	}

	@Test
	@DisplayName("watchlist 지표 값 조회는 ACTUAL 최신 발행 버전만 반환한다")
	void metricValuesReturnsActualLatestOnly() {
		// given
		UserEntity user = userRepository.save(UserEntity.create("values@test.com", "pw", "values", null, UserStatus.ACTIVE));
		RoleEntity role = roleRepository.findByName(RoleName.ROLE_USER).orElseThrow();
		userRoleRepository.save(new UserRoleEntity(user, role));

		CompaniesEntity company = companiesRepository.save(CompaniesEntity.create("00000033", "기업C", "C", "333333", LocalDate.now()));
		service.addWatchlist(user.getId(), company.getId(), "C");

		QuartersEntity q = quartersRepository.save(QuartersEntity.create(2024, 4, 20244, LocalDate.of(2024, 10, 1), LocalDate.of(2024, 12, 31)));
		CompanyReportsEntity report = companyReportsRepository.save(CompanyReportsEntity.create(company, q, null));
		CompanyReportVersionsEntity v1 = companyReportVersionsRepository.save(CompanyReportVersionsEntity.create(report, 1, LocalDateTime.now().minusDays(1), true, null));
		CompanyReportVersionsEntity v2 = companyReportVersionsRepository.save(CompanyReportVersionsEntity.create(report, 2, LocalDateTime.now(), true, null));
		MetricsEntity roe = metricsRepository.findByMetricCode("ROE").orElseThrow();

		metricValuesRepository.save(CompanyReportMetricValuesEntity.create(v1, roe, q, new BigDecimal("10"), MetricValueType.ACTUAL));
		metricValuesRepository.save(CompanyReportMetricValuesEntity.create(v2, roe, q, new BigDecimal("20"), MetricValueType.ACTUAL));
		metricValuesRepository.save(CompanyReportMetricValuesEntity.create(v2, roe, q, new BigDecimal("99"), MetricValueType.PREDICTED));

		// when
		WatchlistMetricValuesResponse response = service.getWatchlistMetricValuesByQuarter(user.getId(), 2024, 4);

		// then
		assertThat(response.quarters()).hasSize(1);
		assertThat(response.quarters().get(0).items()).hasSize(1);
		assertThat(response.quarters().get(0).items().get(0).metricValue()).isEqualByComparingTo("20.0000");
	}

	@Test
	@DisplayName("watchlist 지표 값 범위 조회는 분기별로 그룹핑한다")
	void metricValuesRangeGroupsByQuarter() {
		// given
		UserEntity user = userRepository.save(UserEntity.create("range@test.com", "pw", "range", null, UserStatus.ACTIVE));
		RoleEntity role = roleRepository.findByName(RoleName.ROLE_USER).orElseThrow();
		userRoleRepository.save(new UserRoleEntity(user, role));

		CompaniesEntity company = companiesRepository.save(CompaniesEntity.create("00000044", "기업D", "D", "444444", LocalDate.now()));
		service.addWatchlist(user.getId(), company.getId(), "D");

		QuartersEntity q1 = quartersRepository.save(QuartersEntity.create(2023, 4, 20234, LocalDate.of(2023, 10, 1), LocalDate.of(2023, 12, 31)));
		QuartersEntity q2 = quartersRepository.save(QuartersEntity.create(2024, 1, 20241, LocalDate.of(2024, 1, 1), LocalDate.of(2024, 3, 31)));
		CompanyReportsEntity report1 = companyReportsRepository.save(CompanyReportsEntity.create(company, q1, null));
		CompanyReportsEntity report2 = companyReportsRepository.save(CompanyReportsEntity.create(company, q2, null));
		CompanyReportVersionsEntity v1 = companyReportVersionsRepository.save(CompanyReportVersionsEntity.create(report1, 1, LocalDateTime.now().minusDays(2), true, null));
		CompanyReportVersionsEntity v2 = companyReportVersionsRepository.save(CompanyReportVersionsEntity.create(report2, 1, LocalDateTime.now().minusDays(1), true, null));
		MetricsEntity roe = metricsRepository.findByMetricCode("ROE").orElseThrow();
		metricValuesRepository.save(CompanyReportMetricValuesEntity.create(v1, roe, q1, new BigDecimal("11"), MetricValueType.ACTUAL));
		metricValuesRepository.save(CompanyReportMetricValuesEntity.create(v2, roe, q2, new BigDecimal("22"), MetricValueType.ACTUAL));

		// when
		WatchlistMetricValuesResponse response = service.getWatchlistMetricValuesByQuarterRange(user.getId(), 2023, 4, 2024, 1);

		// then
		assertThat(response.quarters()).hasSize(2);
		assertThat(response.quarters().get(0).year()).isEqualTo(2023);
		assertThat(response.quarters().get(1).year()).isEqualTo(2024);
	}
}
