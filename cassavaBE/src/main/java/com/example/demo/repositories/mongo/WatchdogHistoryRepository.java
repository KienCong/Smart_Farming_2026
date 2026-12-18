package com.example.demo.repositories.mongo;
import com.example.demo.entity.MongoEntity.WatchdogHistory;
import org.springframework.data.mongodb.repository.MongoRepository;
import java.util.*;
public interface WatchdogHistoryRepository extends MongoRepository<WatchdogHistory,String> {
 Optional<WatchdogHistory> findFirstByStationAndActiveTrueOrderByStartTimeDesc(String station);
 List<WatchdogHistory> findByStartTimeBetweenOrderByStartTimeAsc(Date from,Date to);
 List<WatchdogHistory> findByActiveTrue();
 Optional<WatchdogHistory> findFirstByStationOrderByStartTimeDesc(String station);
}
