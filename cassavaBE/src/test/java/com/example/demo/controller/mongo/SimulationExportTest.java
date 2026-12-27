package com.example.demo.controller.mongo;

import com.example.demo.entity.MongoEntity.FieldSimulationResult;
import com.example.demo.entity.MongoEntity.IrrigationHistory;
import com.example.demo.repositories.mongo.FieldSimulationResultRepository;
import com.example.demo.repositories.mongo.IrrigationHistoryRepository;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.ByteArrayInputStream;
import java.time.Instant;
import java.util.Date;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;

/** File xuất từ dữ liệu đã lưu phải có lịch sử tưới của đúng vụ. Repository là mock, không cần Mongo. */
class SimulationExportTest {

    @Test
    void exportContainsSavedIrrigation() throws Exception {
        String start = "2023-03-14T17:00:00Z";
        Date crop = Date.from(Instant.parse(start));
        var results = mock(FieldSimulationResultRepository.class);
        var history = mock(IrrigationHistoryRepository.class);
        when(results.findByFieldIdAndCropStartTimeOrderByTimeAsc("f", crop))
                .thenReturn(List.of(new FieldSimulationResult("f", crop, crop, 0.0, 20.0, 0.0, 0.0)));
        when(history.findByFieldIdAndCropStartTimeOrderByTimeDesc("f", crop)).thenReturn(List.of(
                new IrrigationHistory("f", crop, "2023-03-16 06:00:00", "auto", 10.0, 120.0),
                new IrrigationHistory("f", crop, "2023-03-15 06:00:00", "auto", 10.0, 120.0)));
        SimulationController controller = new SimulationController();
        ReflectionTestUtils.setField(controller, "simulationResultRepository", results);
        ReflectionTestUtils.setField(controller, "irrigationHistoryRepository", history);

        byte[] file = (byte[]) controller.exportExcel("f", start).getBody();

        try (var workbook = WorkbookFactory.create(new ByteArrayInputStream(file))) {
            Sheet sheet = workbook.getSheet("Irrigation");
            assertEquals(2, sheet.getLastRowNum());
            assertEquals("2023-03-15 06:00:00", sheet.getRow(1).getCell(0).getStringCellValue());
            assertEquals(10.0, sheet.getRow(1).getCell(2).getNumericCellValue());
        }
    }
}
