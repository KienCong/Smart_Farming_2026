package com.example.demo.repositories.mongo;
import com.example.demo.entity.MongoEntity.SensorAlertHistory;
import org.springframework.data.mongodb.repository.MongoRepository;
import java.util.*;
public interface SensorAlertHistoryRepository extends MongoRepository<SensorAlertHistory,String> {
 Optional<SensorAlertHistory> findFirstByStationAndSensorAndActiveTrueOrderByStartTimeDesc(String station,String sensor);
 List<SensorAlertHistory> findByStationAndStartTimeBetweenOrderByStartTimeAsc(String station,Date from,Date to);
 List<SensorAlertHistory> findByStartTimeBetweenOrderByStartTimeAsc(Date from,Date to);
 List<SensorAlertHistory> findByActiveTrue();
 Optional<SensorAlertHistory> findFirstByStationAndSensorOrderByStartTimeDesc(String station,String sensor);
}
