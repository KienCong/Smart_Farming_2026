package com.example.demo.entity.MongoEntity;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.util.Date;

@Document(collection = "irrigation_schedule")
public class IrrigationSchedule {

    public enum Status {
        PENDING,
        SENT,
        RUNNING,
        DONE,
        CANCELLED,
        FAILED,
        NO_ACK,
        /** Pi đã nhận lệnh nhưng chưa xác nhận bơm bật/tắt (hoặc chưa xác nhận đã dừng). */
        UNKNOWN_PUMP_STATUS
    }

    @Id
    private String id;

    private String fieldId;
    private Integer valveId;
    private Date scheduledTime;
    private Double durationSeconds;
    private Double amount;
    private String userName;
    private Status status;
    private Date createdAt;
    private Date updatedAt;
    private Date sentAt;
    private Date startedAt;
    private Date finishedAt;
    private String errorMessage;
    private Integer pumpStatusCode;
    private String pumpStatusDescription;

    // --- theo dõi gửi lệnh / retry ---
    private int sendAttempts;      // số lần đã publish lệnh bật
    private Date lastSentAt;       // lần publish lệnh bật gần nhất
    private Date receivedAt;       // Pi báo đã nhận lệnh (field/fieldN/cmd/received)
    private Date stopRequestedAt;  // người dùng bấm dừng
    private Date lastStopSentAt;   // lần publish lệnh tắt gần nhất
    private int stopAttempts;      // số lần đã publish lệnh tắt

    public IrrigationSchedule() {
    }

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }

    public String getFieldId() { return fieldId; }
    public void setFieldId(String fieldId) { this.fieldId = fieldId; }

    public Integer getValveId() { return valveId; }
    public void setValveId(Integer valveId) { this.valveId = valveId; }

    public Date getScheduledTime() { return scheduledTime; }
    public void setScheduledTime(Date scheduledTime) { this.scheduledTime = scheduledTime; }

    public Double getDurationSeconds() { return durationSeconds; }
    public void setDurationSeconds(Double durationSeconds) { this.durationSeconds = durationSeconds; }

    public Double getAmount() { return amount; }
    public void setAmount(Double amount) { this.amount = amount; }

    public String getUserName() { return userName; }
    public void setUserName(String userName) { this.userName = userName; }

    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }

    public Date getCreatedAt() { return createdAt; }
    public void setCreatedAt(Date createdAt) { this.createdAt = createdAt; }

    public Date getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Date updatedAt) { this.updatedAt = updatedAt; }

    public Date getSentAt() { return sentAt; }
    public void setSentAt(Date sentAt) { this.sentAt = sentAt; }

    public Date getStartedAt() { return startedAt; }
    public void setStartedAt(Date startedAt) { this.startedAt = startedAt; }

    public Date getFinishedAt() { return finishedAt; }
    public void setFinishedAt(Date finishedAt) { this.finishedAt = finishedAt; }

    public Integer getPumpStatusCode(){return pumpStatusCode;} public void setPumpStatusCode(Integer v){pumpStatusCode=v;}
    public String getPumpStatusDescription(){return pumpStatusDescription;} public void setPumpStatusDescription(String v){pumpStatusDescription=v;}

    public String getErrorMessage() { return errorMessage; }
    public void setErrorMessage(String errorMessage) { this.errorMessage = errorMessage; }

    public int getSendAttempts() { return sendAttempts; }
    public void setSendAttempts(int sendAttempts) { this.sendAttempts = sendAttempts; }

    public Date getLastSentAt() { return lastSentAt; }
    public void setLastSentAt(Date lastSentAt) { this.lastSentAt = lastSentAt; }

    public Date getReceivedAt() { return receivedAt; }
    public void setReceivedAt(Date receivedAt) { this.receivedAt = receivedAt; }

    public Date getStopRequestedAt() { return stopRequestedAt; }
    public void setStopRequestedAt(Date stopRequestedAt) { this.stopRequestedAt = stopRequestedAt; }

    public Date getLastStopSentAt() { return lastStopSentAt; }
    public void setLastStopSentAt(Date lastStopSentAt) { this.lastStopSentAt = lastStopSentAt; }

    public int getStopAttempts() { return stopAttempts; }
    public void setStopAttempts(int stopAttempts) { this.stopAttempts = stopAttempts; }
}
