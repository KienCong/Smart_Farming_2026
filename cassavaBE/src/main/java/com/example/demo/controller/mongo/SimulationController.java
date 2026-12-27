package com.example.demo.controller.mongo;


import com.example.demo.entity.MongoEntity.Field;
import com.example.demo.entity.MongoEntity.FieldSimulationResult;
import com.example.demo.entity.MongoEntity.IrrigationHistory;
import com.example.demo.entity.SimulationSample;
import com.example.demo.repositories.mongo.FieldMongoRepository;
import com.example.demo.repositories.mongo.FieldSimulationResultRepository;
import com.example.demo.repositories.mongo.IrrigationHistoryRepository;
import com.example.demo.service.Mongo.FieldSimulator;

import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import java.util.Base64;


@CrossOrigin(origins = "http://localhost:5173")
@RestController
@RequestMapping("/simulation")
public class SimulationController {
   @Autowired
   private FieldSimulator fieldSimulator;

   @Autowired
   private FieldSimulationResultRepository simulationResultRepository;

   @Autowired
   private FieldMongoRepository fieldMongoRepository;

   @Autowired
   private IrrigationHistoryRepository irrigationHistoryRepository;

    // API: GET http://localhost:8081/simulation/run?fieldId=fieldTest
    @GetMapping("/run")
    public ResponseEntity<?> runModelSimulation(
            @RequestParam String fieldId
            ) {
        try {
            Map<String, Object> result = fieldSimulator.runSimulation(fieldId);
            return ResponseEntity.ok(result);
        } catch (Exception e) {
            return ResponseEntity.status(500).body("Lỗi mô phỏng: " + e.getMessage());
        }
    }

    @GetMapping("/chart")
    public ResponseEntity<?> getChart(
            @RequestParam String fieldId,
            @RequestParam(required = false) String cropStartTime) {

        Date crop = (cropStartTime == null || cropStartTime.isBlank())
                ? null
                : Date.from(Instant.parse(cropStartTime));

        if (crop == null) {
            Field field = fieldMongoRepository.findById(fieldId).orElse(null);
            if (field != null) crop = field.getStartTime();
        }

        List<FieldSimulationResult> data = crop != null
                ? simulationResultRepository.findByFieldIdAndCropStartTimeOrderByTimeAsc(fieldId, crop)
                : simulationResultRepository.findByFieldIdOrderByTimeAsc(fieldId);

        List<Double> labels = new ArrayList<>();
        List<Double> yield = new ArrayList<>();
        List<Double> irrigation = new ArrayList<>();
        List<Double> leafArea = new ArrayList<>();
        List<String> days = new ArrayList<>();

        for (FieldSimulationResult r : data) {
            // days
            days.add(r.getTime().toString());
            // labels
            labels.add(r.getLabileCarbon());
            yield.add(r.getYield());
            irrigation.add(r.getIrrigation());
            leafArea.add(r.getLeafArea());
        }

        Map<String, Object> result = new HashMap<>();
        result.put("day", days);
        result.put("labels", labels);
        result.put("yield", yield);
        result.put("irrigation", irrigation);
        result.put("leafArea", leafArea);

        return ResponseEntity.ok(result);
    }
 private byte[] buildResultWorkbook(List<FieldSimulationResult> rows,
                                   List<com.example.demo.entity.HistoryIrrigation> irr) throws IOException {
    try (Workbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
        CellStyle bold = wb.createCellStyle();
        Font f = wb.createFont();
        f.setBold(true);
        bold.setFont(f);
        CellStyle dateStyle = wb.createCellStyle();
        dateStyle.setDataFormat(wb.getCreationHelper().createDataFormat().getFormat("yyyy-mm-dd"));

        // Sheet 1: kết quả mô phỏng
        Sheet s1 = wb.createSheet("Simulation");
        String[] h1 = {"Date", "Yield", "Irrigation (mm)", "Leaf Area", "Labile Carbon"};
        Row hr = s1.createRow(0);
        for (int i = 0; i < h1.length; i++) {
            Cell c = hr.createCell(i);
            c.setCellValue(h1[i]);
            c.setCellStyle(bold);
        }
        int ri = 1;
        for (FieldSimulationResult r : rows) {
            Row row = s1.createRow(ri++);
            Cell d = row.createCell(0);
            d.setCellValue(r.getTime());
            d.setCellStyle(dateStyle);
            row.createCell(1).setCellValue(r.getYield());
            row.createCell(2).setCellValue(r.getIrrigation());
            row.createCell(3).setCellValue(r.getLeafArea());
            row.createCell(4).setCellValue(r.getLabileCarbon());
        }
        for (int i = 0; i < h1.length; i++) s1.autoSizeColumn(i);

        // Sheet 2: lịch sử tưới
        Sheet s2 = wb.createSheet("Irrigation");
        String[] h2 = {"Time", "User", "Amount (mm)", "Duration (min)"};
        Row hr2 = s2.createRow(0);
        for (int i = 0; i < h2.length; i++) {
            Cell c = hr2.createCell(i);
            c.setCellValue(h2[i]);
            c.setCellStyle(bold);
        }
        int r2 = 1;
        if (irr != null) {
            for (com.example.demo.entity.HistoryIrrigation h : irr) {
                Row row = s2.createRow(r2++);
                row.createCell(0).setCellValue(h.getTime());
                row.createCell(1).setCellValue(h.getUserName());
                row.createCell(2).setCellValue(h.getAmount());
                row.createCell(3).setCellValue(h.getDuration());
            }
        }
        for (int i = 0; i < h2.length; i++) s2.autoSizeColumn(i);

        writeMetricSheet(wb, rows, "Actual_ET", "Actual ET (mm/hour)", SimulationSample::actualEt);
        writeMetricSheet(wb, rows, "ET0", "ET0 (mm/hour)", SimulationSample::et0);
        writeMetricSheet(wb, rows, "thEquiv", "thEquiv (m3/m3)", SimulationSample::thEquiv);
        wb.write(out);
        return out.toByteArray();
    }
}

    private void writeMetricSheet(Workbook wb, List<FieldSimulationResult> results, String name,
                                  String valueHeader, Function<SimulationSample, Double> getValue) {
        Sheet sheet = wb.createSheet(name);
        Row header = sheet.createRow(0);
        header.createCell(0).setCellValue("Time");
        header.createCell(1).setCellValue(valueHeader);
        int nextRow = 1;
        for (FieldSimulationResult result : results) {
            for (SimulationSample sample : result.getSamples()) {
                Double value = getValue.apply(sample);
                if (value == null) continue;
                Row row = sheet.createRow(nextRow++);
                row.createCell(0).setCellValue(sample.time());
                row.createCell(1).setCellValue(value);
            }
        }
        sheet.setColumnWidth(0, 22 * 256);
        sheet.setColumnWidth(1, 24 * 256);
    }

    // POST http://localhost:8081/simulation/import  (multipart: fieldId, file)
// @PostMapping("/import")
// public ResponseEntity<?> importAndSimulate(
//         @RequestParam String fieldId,
//         @RequestParam("file") MultipartFile file) {
//     try {
//         if (file.isEmpty()) {
//             return ResponseEntity.badRequest().body("File rỗng");
//         }
//         Map<String, Object> res = fieldSimulator.runSimulationFromExcel(fieldId, file.getInputStream());

//         @SuppressWarnings("unchecked")
//         List<FieldSimulationResult> rows = (List<FieldSimulationResult>) res.get("rows");
//         @SuppressWarnings("unchecked")
//         List<com.example.demo.entity.HistoryIrrigation> irr =
//                 (List<com.example.demo.entity.HistoryIrrigation>) res.get("irrigation");

//         byte[] xlsx = buildResultWorkbook(rows, irr); // hàm ở câu trả lời trước

//         return ResponseEntity.ok()
//                 .header(HttpHeaders.CONTENT_DISPOSITION,
//                         "attachment; filename=\"simulation_import_" + fieldId + ".xlsx\"")
//                 .contentType(MediaType.parseMediaType(
//                         "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
//                 .body(xlsx);
//     } catch (IllegalArgumentException e) {
//         return ResponseEntity.badRequest().body(e.getMessage());
//     } catch (Exception e) {
//         return ResponseEntity.status(500).body("Lỗi import: " + e.getMessage());
//     }
// }
    @PostMapping("/import")
    public ResponseEntity<?> importAndSimulate(
            @RequestParam String fieldId,
            @RequestParam("file") MultipartFile file) {
        try {
            if (file.isEmpty()) {
                return ResponseEntity.badRequest().body("File rỗng");
            }
            Map<String, Object> res = fieldSimulator.runSimulationFromExcel(fieldId, file.getInputStream());

            @SuppressWarnings("unchecked")
            List<FieldSimulationResult> rows = (List<FieldSimulationResult>) res.get("rows");
            @SuppressWarnings("unchecked")
            List<com.example.demo.entity.HistoryIrrigation> irr =
                    (List<com.example.demo.entity.HistoryIrrigation>) res.get("irrigation");

            byte[] xlsx = buildResultWorkbook(rows, irr);

            // Cùng định dạng với /chart để frontend dùng lại code vẽ biểu đồ
            List<String> days = new ArrayList<>();
            List<Double> labels = new ArrayList<>();
            List<Double> yields = new ArrayList<>();
            List<Double> irrigation = new ArrayList<>();
            List<Double> leafArea = new ArrayList<>();
            for (FieldSimulationResult r : rows) {
                days.add(r.getTime().toString());
                labels.add(r.getLabileCarbon());
                yields.add(r.getYield());
                irrigation.add(r.getIrrigation());
                leafArea.add(r.getLeafArea());
            }

            List<Map<String, Object>> events = new ArrayList<>();
            for (com.example.demo.entity.HistoryIrrigation h : irr) {
                Map<String, Object> e = new HashMap<>();
                e.put("time", h.getTime());
                e.put("amount", h.getAmount());
                e.put("duration", h.getDuration());
                events.add(e);
            }

            Map<String, Object> body = new HashMap<>();
            body.put("day", days);
            body.put("labels", labels);
            body.put("yield", yields);
            body.put("irrigation", irrigation);
            body.put("leafArea", leafArea);
            body.put("irrigationEvents", events);
            body.put("fileBase64", Base64.getEncoder().encodeToString(xlsx));
            return ResponseEntity.ok(body);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(e.getMessage());
        } catch (Exception e) {
            return ResponseEntity.status(500).body("Lỗi import: " + e.getMessage());
        }
    }
        // Lấy kết quả đã lưu của vụ (cùng logic với /chart)
    private Date resolveCrop(String fieldId, String cropStartTime) {
        if (cropStartTime != null && !cropStartTime.isBlank()) {
            return Date.from(Instant.parse(cropStartTime));
        }
        return fieldMongoRepository.findById(fieldId).map(Field::getStartTime).orElse(null);
    }

    /** Lịch sử tưới đã lưu của đúng vụ đang xuất, theo thứ tự thời gian tăng dần. */
    private List<com.example.demo.entity.HistoryIrrigation> loadIrrigation(String fieldId, Date crop) {
        List<IrrigationHistory> saved = crop != null
                ? irrigationHistoryRepository.findByFieldIdAndCropStartTimeOrderByTimeDesc(fieldId, crop)
                : irrigationHistoryRepository.findByFieldIdOrderByTimeDesc(fieldId);
        List<com.example.demo.entity.HistoryIrrigation> result = new ArrayList<>();
        for (int i = saved.size() - 1; i >= 0; i--) {
            IrrigationHistory h = saved.get(i);
            if (h.getAmount() == null || h.getDuration() == null) continue;
            result.add(new com.example.demo.entity.HistoryIrrigation(
                    h.getTime(), h.getUserName(), h.getAmount(), h.getDuration()));
        }
        return result;
    }

    private List<FieldSimulationResult> loadResults(String fieldId, Date crop) {
        return crop != null
                ? simulationResultRepository.findByFieldIdAndCropStartTimeOrderByTimeAsc(fieldId, crop)
                : simulationResultRepository.findByFieldIdOrderByTimeAsc(fieldId);
    }

    // GET http://localhost:8081/simulation/export?fieldId=fieldTest&cropStartTime=...
    @GetMapping("/export")
    public ResponseEntity<?> exportExcel(
            @RequestParam String fieldId,
            @RequestParam(required = false) String cropStartTime) {
        try {
            Date crop = resolveCrop(fieldId, cropStartTime);
            List<FieldSimulationResult> data = loadResults(fieldId, crop);
            if (data.isEmpty()) {
                return ResponseEntity.status(404).body("Chưa có kết quả mô phỏng để xuất");
            }

            byte[] file = buildResultWorkbook(data, loadIrrigation(fieldId, crop));

            return ResponseEntity.ok()
                    .header(HttpHeaders.CONTENT_DISPOSITION,
                            "attachment; filename=\"simulation_" + fieldId + ".xlsx\"")
                    .contentType(MediaType.parseMediaType(
                            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                    .body(file);
        } catch (Exception e) {
            return ResponseEntity.status(500).body("Lỗi xuất file: " + e.getMessage());
        }
    }
}
