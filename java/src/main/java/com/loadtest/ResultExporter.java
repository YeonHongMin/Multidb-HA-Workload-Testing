package com.loadtest;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.FileWriter;
import java.io.IOException;
import java.io.PrintWriter;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class ResultExporter {
    private static final Logger logger = LoggerFactory.getLogger(ResultExporter.class);
    private static final Gson gson = new GsonBuilder().setPrettyPrinting().create();

    public static void exportCsv(String filepath, Map<String, Object> stats,
                                 List<Map<String, Object>> timeSeries,
                                 Map<String, Object> config,
                                 Map<String, Map<String, Object>> perTableStatistics) {
        try (PrintWriter writer = new PrintWriter(new FileWriter(filepath))) {
            writer.println("# Configuration");
            for (Map.Entry<String, Object> entry : config.entrySet()) {
                writer.println("# " + entry.getKey() + "," + entry.getValue());
            }
            writer.println();

            writer.println("# Final Statistics");
            for (Map.Entry<String, Object> entry : stats.entrySet()) {
                writer.println("# " + entry.getKey() + "," + entry.getValue());
            }
            writer.println();

            if (!perTableStatistics.isEmpty()) {
                writer.println("# Per Table Statistics");
                writer.println("tableName,workers,transactions,errors,misses");
                for (Map.Entry<String, Map<String, Object>> entry : perTableStatistics.entrySet()) {
                    Map<String, Object> values = entry.getValue();
                    writer.println(entry.getKey() + "," + values.get("workers") + "," +
                            values.get("transactions") + "," + values.get("errors") + "," + values.get("misses"));
                }
                writer.println();
            }

            if (!timeSeries.isEmpty()) {
                writer.println("# Time Series Data");
                Map<String, Object> first = timeSeries.get(0);
                writer.println(String.join(",", first.keySet()));

                for (Map<String, Object> record : timeSeries) {
                    StringBuilder sb = new StringBuilder();
                    for (Object value : record.values()) {
                        if (sb.length() > 0) sb.append(",");
                        sb.append(value != null ? value.toString() : "");
                    }
                    writer.println(sb);
                }
            }

            logger.info("Results exported to CSV: {}", filepath);
        } catch (IOException e) {
            logger.error("Failed to export CSV: {}", e.getMessage());
        }
    }

    public static void exportJson(String filepath, Map<String, Object> stats,
                                  List<Map<String, Object>> timeSeries,
                                  Map<String, Object> config,
                                  Map<String, Double> latencyStats,
                                  Map<String, Map<String, Object>> perTableStatistics) {
        Map<String, Object> result = new LinkedHashMap<>();

        Map<String, Object> testInfo = new LinkedHashMap<>();
        testInfo.put("timestamp", Instant.now().toString());
        testInfo.put("version", "0.2.9");
        result.put("testInfo", testInfo);

        result.put("configuration", config);
        result.put("finalStatistics", stats);
        result.put("latencyStatistics", latencyStats);
        result.put("perTableStatistics", perTableStatistics);
        result.put("timeSeries", timeSeries);

        try (PrintWriter writer = new PrintWriter(new FileWriter(filepath))) {
            writer.println(gson.toJson(result));
            logger.info("Results exported to JSON: {}", filepath);
        } catch (IOException e) {
            logger.error("Failed to export JSON: {}", e.getMessage());
        }
    }
}
