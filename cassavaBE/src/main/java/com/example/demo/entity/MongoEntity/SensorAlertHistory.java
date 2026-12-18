package com.example.demo.entity.MongoEntity;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;
import java.util.Date;

@Document(collection = "sensor_fault_history")
public class SensorAlertHistory {
    @Id private String id;
    private String station; // Weather, Field1..Field4
    private String sensor;  // Rad, Rain, Humid, Temp, Wind, Humid30, Humid60
    private int status;
    private Date startTime;
    private Date endTime;
    private boolean active;
    public String getId(){return id;} public void setId(String v){id=v;}
    public String getStation(){return station;} public void setStation(String v){station=v;}
    public String getSensor(){return sensor;} public void setSensor(String v){sensor=v;}
    public int getStatus(){return status;} public void setStatus(int v){status=v;}
    public Date getStartTime(){return startTime;} public void setStartTime(Date v){startTime=v;}
    public Date getEndTime(){return endTime;} public void setEndTime(Date v){endTime=v;}
    public boolean isActive(){return active;} public void setActive(boolean v){active=v;}
}
