package com.example.demo.entity;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Lượng nước trong lịch sử tưới phải đúng bằng lượng nước đi vào mô hình, từng ngày một. */
class FieldIrrigationTest {

    private static Field run(String season, double fieldCapacity, double hours, boolean auto) {
        Field field = new Field("test");
        field.fieldCapacity = fieldCapacity;
        field.irrigationDuration = hours;
        field.autoIrrigation = auto;
        field.loadAllWeather("Weather_Data_" + season + "_Converted.csv");
        field.simulate();
        return field;
    }

    @ParameterizedTest
    @CsvSource({"23_24,60,2", "23_24,70,2", "23_24,60,1.5", "2025_2026,60,2", "2025_2026,70,0.5"})
    void historyMatchesSimulation(String season, double fieldCapacity, double hours) {
        Field field = run(season, fieldCapacity, hours, true);
        List<Double> cumulative = field._results.get(2);
        double start = field._results.get(8).get(0);
        double[] perDay = new double[cumulative.size()];
        for (HistoryIrrigation event : field.listHistory) {
            perDay[(int) Math.floor(event.getSimulationT() - start) + 1] += event.getAmount();
            assertTrue(event.getTime().endsWith(" 06:00:00") || event.getTime().endsWith(" 16:00:00"), event.getTime());
        }
        assertFalse(field.listHistory.isEmpty());
        for (int i = 1; i < perDay.length; i++) {
            assertEquals(perDay[i], cumulative.get(i) - cumulative.get(i - 1), 1e-6, "ngày thứ " + i);
        }
    }

    @ParameterizedTest
    @CsvSource("23_24")
    void nothingIsRecordedWhenAutoIrrigationIsOff(String season) {
        Field field = run(season, 70, 2, false);
        List<Double> cumulative = field._results.get(2);
        assertTrue(field.listHistory.isEmpty());
        assertEquals(0.0, cumulative.get(cumulative.size() - 1));
    }
}
