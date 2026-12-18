package com.example.demo.service.Mongo;

import com.example.demo.entity.MongoEntity.SensorAlertHistory;
import com.example.demo.entity.MongoEntity.WatchdogHistory;
import com.example.demo.repositories.mongo.SensorAlertHistoryRepository;
import com.example.demo.repositories.mongo.WatchdogHistoryRepository;
import org.springframework.stereotype.Service;
import java.util.*;

@Service
public class SensorAlertService {
 private final SensorAlertHistoryRepository sensorRepo;
 private final WatchdogHistoryRepository watchdogRepo;
 public SensorAlertService(SensorAlertHistoryRepository s, WatchdogHistoryRepository w){sensorRepo=s;watchdogRepo=w;}
 private static final String[] WEATHER={"Rad","Rain","Humid","Temp","Wind"};
 private static final String[] FIELD={"Humid30","Humid60"};

 public synchronized void accept(String topic, byte[] p) {
  if(p==null || p.length<2) throw new IllegalArgumentException("Alert payload must be 2 bytes");
  String station; boolean weather;
  if("Weather/alert".equals(topic)){station="Weather";weather=true;}
  else if(topic.matches("Field/Field[1-4]/alert")){station=topic.split("/")[1];weather=false;}
  else return;
  int wd=p[0]&0xff, mask=p[1]&0xff; Date now=new Date();
  String[] names=weather?WEATHER:FIELD; int[] bits=weather?new int[]{7,6,5,4,3}:new int[]{7,6};
  for(int i=0;i<names.length;i++) updateSensor(station,names[i],(mask>>bits[i])&1,now);
  int reason=wd&0x03;
  boolean recovery=(wd&0x04)!=0;   // bit 2: Pi3 báo trạm đã có dữ liệu trở lại (Recovery Alert)
  if(recovery) markStationOnline(station);
  else if(reason==1) updateWatchdog(station,"No ACK",now);
  else if(reason==2) updateWatchdog(station,"No Data",now);
  // Reason = 0 mà không có bit recovery chỉ là cập nhật trạng thái cảm biến: không đóng sự kiện watchdog đang mở.
 }
 private void updateSensor(String station,String sensor,int bit,Date now){
  Optional<SensorAlertHistory> active=sensorRepo.findFirstByStationAndSensorAndActiveTrueOrderByStartTimeDesc(station,sensor);
  if(bit==1 && active.isEmpty()){
   SensorAlertHistory h=new SensorAlertHistory();h.setStation(station);h.setSensor(sensor);h.setStatus(1);h.setStartTime(now);h.setActive(true);sensorRepo.save(h);
  } else if(bit==0 && active.isPresent()){
   SensorAlertHistory h=active.get();h.setStatus(0);h.setEndTime(now);h.setActive(false);sensorRepo.save(h);
  }
 }
 private void updateWatchdog(String station,String status,Date now){
  Optional<WatchdogHistory> active=watchdogRepo.findFirstByStationAndActiveTrueOrderByStartTimeDesc(station);
  if(active.isPresent()){
   WatchdogHistory h=active.get();
   if(status.equals(h.getStatus())) return;
   h.setEndTime(now);h.setActive(false);watchdogRepo.save(h);
  }
  WatchdogHistory h=new WatchdogHistory();h.setStation(station);h.setStatus(status);h.setStartTime(now);h.setActive(true);watchdogRepo.save(h);
 }
 public Map<String,Object> current(){
  Map<String,Object> out=new LinkedHashMap<>();
  List<Map<String,Object>> sensors=new ArrayList<>();
  for(String st:stations()) for(String sn:st.equals("Weather")?WEATHER:FIELD){
   Optional<SensorAlertHistory> h=sensorRepo.findFirstByStationAndSensorOrderByStartTimeDesc(st,sn);
   Map<String,Object> row=new LinkedHashMap<>();row.put("station",st);row.put("sensor",sn);row.put("status",h.map(x->x.isActive()?"Error":"OK").orElse("OK"));row.put("alertStart",h.map(SensorAlertHistory::getStartTime).orElse(null));row.put("alertEnd",h.map(SensorAlertHistory::getEndTime).orElse(null));sensors.add(row);
  }
  List<Map<String,Object>> watchdog=new ArrayList<>();
  for(String st:stations()){
   Optional<WatchdogHistory> h=watchdogRepo.findFirstByStationOrderByStartTimeDesc(st);
   Map<String,Object> row=new LinkedHashMap<>();row.put("station",st);row.put("status",h.map(x->x.isActive()?x.getStatus():"OK").orElse("OK"));row.put("alertStart",h.map(WatchdogHistory::getStartTime).orElse(null));row.put("alertEnd",h.map(WatchdogHistory::getEndTime).orElse(null));watchdog.add(row);
  }
  out.put("sensors",sensors);out.put("watchdogs",watchdog);return out;
 }
 private List<String> stations(){return Arrays.asList("Weather","Field1","Field2","Field3","Field4");}
 public List<SensorAlertHistory> sensorHistory(Date from,Date to,String station){
  if(station!=null&&!station.isBlank()) return sensorRepo.findByStationAndStartTimeBetweenOrderByStartTimeAsc(station,from,to);
  return sensorRepo.findByStartTimeBetweenOrderByStartTimeAsc(from,to);
 }
 public List<WatchdogHistory> watchdogHistory(Date from,Date to){return watchdogRepo.findByStartTimeBetweenOrderByStartTimeAsc(from,to);}
 public synchronized void markStationOnline(String station){
  watchdogRepo.findFirstByStationAndActiveTrueOrderByStartTimeDesc(station).ifPresent(h->{h.setEndTime(new Date());h.setActive(false);watchdogRepo.save(h);});
 }
 public List<SensorAlertHistory> allSensorHistory(Date from,Date to){return sensorHistory(from,to,null);}
}
