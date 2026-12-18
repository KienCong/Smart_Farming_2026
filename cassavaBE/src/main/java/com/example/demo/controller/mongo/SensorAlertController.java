package com.example.demo.controller.mongo;
import com.example.demo.service.Mongo.SensorAlertService;
import com.example.demo.entity.MongoEntity.SensorAlertHistory;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.*;
import java.text.SimpleDateFormat;
import java.util.*;
import java.nio.charset.StandardCharsets;
import org.springframework.http.*;
@RestController
@RequestMapping("/api/sensor-alerts")
@CrossOrigin(origins={"http://localhost:5173"})
public class SensorAlertController {
 private final SensorAlertService service;
 public SensorAlertController(SensorAlertService s){service=s;}
 @GetMapping("/current") public Map<String,Object> current(){return service.current();}
 @GetMapping("/history") public List<SensorAlertHistory> history(@RequestParam String startDate,@RequestParam String endDate,@RequestParam(required=false) String station){return service.sensorHistory(date(startDate,false),date(endDate,true),station);}
 @GetMapping(value="/export",produces="text/csv") public ResponseEntity<byte[]> export(@RequestParam String startDate,@RequestParam String endDate,@RequestParam(required=false) String station){
  List<SensorAlertHistory> rows=service.sensorHistory(date(startDate,false),date(endDate,true),station);
  StringBuilder b=new StringBuilder("station,sensor,status,startTime,endTime,active\n"); SimpleDateFormat f=new SimpleDateFormat("yyyy-MM-dd HH:mm:ss");
  for(SensorAlertHistory h:rows)b.append(csv(h.getStation())).append(',').append(csv(h.getSensor())).append(',').append(h.getStatus()).append(',').append(h.getStartTime()==null?"":f.format(h.getStartTime())).append(',').append(h.getEndTime()==null?"":f.format(h.getEndTime())).append(',').append(h.isActive()).append('\n');
  return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION,"attachment; filename=sensor-alert-history.csv").contentType(MediaType.parseMediaType("text/csv; charset=UTF-8")).body(b.toString().getBytes(StandardCharsets.UTF_8));
 }
 private Date date(String s,boolean end){try{if(s.length()==10){java.time.LocalDate d=java.time.LocalDate.parse(s);return Date.from((end?d.plusDays(1).atStartOfDay(java.time.ZoneId.systemDefault()):d.atStartOfDay(java.time.ZoneId.systemDefault())).toInstant().minusMillis(end?1:0));}return Date.from(java.time.Instant.parse(s));}catch(Exception e){throw new IllegalArgumentException("Invalid date: "+s);}}
 private String csv(String s){return "\""+(s==null?"":s.replace("\"","\"\""))+"\"";}
}
