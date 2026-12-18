package com.example.demo.entity.MongoEntity;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;
import java.util.Date;
@Document(collection="watchdog_history")
public class WatchdogHistory {
 @Id private String id; private String station; private String status; private Date startTime; private Date endTime; private boolean active;
 public String getId(){return id;} public void setId(String v){id=v;} public String getStation(){return station;} public void setStation(String v){station=v;}
 public String getStatus(){return status;} public void setStatus(String v){status=v;} public Date getStartTime(){return startTime;} public void setStartTime(Date v){startTime=v;}
 public Date getEndTime(){return endTime;} public void setEndTime(Date v){endTime=v;} public boolean isActive(){return active;} public void setActive(boolean v){active=v;}
}
