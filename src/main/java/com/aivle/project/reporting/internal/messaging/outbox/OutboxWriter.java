package com.aivle.project.reporting.internal.messaging.outbox;
import com.aivle.project.reporting.api.ReportEventType;
import org.springframework.stereotype.Component;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.aivle.project.reporting.internal.company.reportrequest.entity.ReportRequestEntity;
import java.time.Instant;
import java.util.UUID;
@Component public class OutboxWriter {
	private final boolean directJob;

	public boolean usesDirectJob() { return directJob; }
	public void appendQuarantine(UUID quarantineId,UUID eventId,java.util.Map<String,Object> metadata){
		requireTransaction();var envelope=java.util.Map.of("eventId",eventId,"eventType","MESSAGE_QUARANTINED","schemaVersion",1,"requestId",quarantineId,"occurredAt",Instant.now(),"payload",metadata);
		try{jdbc.update("INSERT INTO outbox_events(id,aggregatetype,aggregateid,type,destination,payload) VALUES(?,'custom_report_quarantine',?,'MESSAGE_QUARANTINED','sentinel.custom-report.dlt.v1',?)",eventId.toString(),quarantineId.toString(),mapper.writeValueAsString(envelope));}catch(com.fasterxml.jackson.core.JsonProcessingException invalid){throw new IllegalArgumentException("Invalid quarantine envelope");}
	}
	public void appendReplay(ReportEvent event,UUID originalEventId){
		requireTransaction();if(event.eventType()!=ReportEventType.REQUEST_ACCEPTED)throw new IllegalArgumentException("Invalid replay type");
		try{jdbc.update("INSERT INTO outbox_events(id,aggregatetype,aggregateid,type,destination,payload,original_event_id) VALUES(?,'custom_report',?,'REQUEST_ACCEPTED','sentinel.custom-report.request.v1',?,?)",event.eventId().toString(),event.requestId().toString(),mapper.writeValueAsString(event),originalEventId==null?null:originalEventId.toString());}catch(com.fasterxml.jackson.core.JsonProcessingException invalid){throw new IllegalArgumentException("Invalid replay envelope");}
	}
	private void requireTransaction(){if(!TransactionSynchronizationManager.isActualTransactionActive())throw new IllegalStateException("Outbox requires a participating transaction");}
	private final JdbcTemplate jdbc;private final ObjectMapper mapper;
	public OutboxWriter(JdbcTemplate jdbc, ObjectMapper mapper,
		@org.springframework.beans.factory.annotation.Value("${custom-report.messaging.direct-job:false}") boolean directJob,
		@org.springframework.beans.factory.annotation.Value("${custom-report.messaging.enabled:false}") boolean messaging,
		@org.springframework.beans.factory.annotation.Value("${custom-report.status-cache.enabled:false}") boolean statusCache) {
		if (directJob && (messaging || statusCache))
			throw new IllegalStateException("직접 작업 등록과 Kafka 소비 또는 상태 캐시를 함께 사용할 수 없습니다.");
		this.jdbc = jdbc;
		this.mapper = mapper;
		this.directJob = directJob;
	}
	public ReportEvent event(ReportRequestEntity r,ReportEventType type){return new ReportEvent(UUID.randomUUID(),type,1,r.id(),Instant.now(),new ReportEvent.Payload(r.companyId(),r.targetQuarterKey(),r.snapshotId(),r.inputHash(),r.instructions(),r.stateVersion(),r.status()));}
	public void append(ReportEvent event) {
		if(!TransactionSynchronizationManager.isActualTransactionActive())throw new IllegalStateException("Outbox requires a participating transaction");
		if (directJob) {
			if (event.eventType() != ReportEventType.STATUS_CHANGED)
				throw new IllegalStateException("직접 접수 모드에서는 이벤트 발행 불가");
			return;
		}
		String destination=switch(event.eventType()){case REQUEST_ACCEPTED->"sentinel.custom-report.request.v1";case STATUS_CHANGED->"sentinel.custom-report.status.v1";case MESSAGE_QUARANTINED->"sentinel.custom-report.dlt.v1";};
		try{jdbc.update("INSERT INTO outbox_events(id,aggregatetype,aggregateid,type,destination,payload) VALUES(?,'custom_report',?,?,?,?)",event.eventId().toString(),event.requestId().toString(),event.eventType().name(),destination,mapper.writeValueAsString(event));}
		catch(com.fasterxml.jackson.core.JsonProcessingException invalid){throw new IllegalArgumentException("Invalid event envelope",invalid);}
	}
}
