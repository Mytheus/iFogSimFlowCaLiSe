package org.fog.utils;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Tracks RAW_DATA ingestion into the fog/cloud processing pipeline: the moment a device
 * that hosts an app's processingModule receives raw sensor data, before any
 * buffering/offload logic acts on it. Global/static like NetworkUsageMonitor - one
 * simulation run per JVM invocation, no reset needed.
 *
 * A buffered tuple that is executed locally is re-delivered to the same device via a
 * second TUPLE_ARRIVAL event (see FogDevice.sendBufferedTuples); without deduplication
 * that would be recorded as ingestion twice. cloudletId uniquely and stably identifies
 * the physical Tuple object across both deliveries, so it's used to record each tuple
 * exactly once regardless of how many times it re-enters the arrival handler.
 */
public class IngestionMonitor {

    public static final double WINDOW_SIZE = 100.0; // seconds

    private static Map<Integer, Double> bytesPerWindow = new HashMap<Integer, Double>();
    private static Map<Integer, Integer> tuplesPerWindow = new HashMap<Integer, Integer>();
    private static Set<Integer> countedCloudletIds = new HashSet<Integer>();

    public static void recordIngestion(int cloudletId, double simTime, double bytes) {
        if (!countedCloudletIds.add(cloudletId)) {
            return; // already counted this exact tuple
        }
        int window = (int) (simTime / WINDOW_SIZE);
        Double currentBytes = bytesPerWindow.get(window);
        bytesPerWindow.put(window, (currentBytes != null ? currentBytes : 0.0) + bytes);
        Integer currentCount = tuplesPerWindow.get(window);
        tuplesPerWindow.put(window, (currentCount != null ? currentCount : 0) + 1);
    }

    public static Map<Integer, Double> getBytesPerWindow() {
        return new TreeMap<Integer, Double>(bytesPerWindow);
    }

    public static Map<Integer, Integer> getTuplesPerWindow() {
        return new TreeMap<Integer, Integer>(tuplesPerWindow);
    }

    public static double getTotalBytesIngested() {
        double total = 0;
        for (double b : bytesPerWindow.values()) {
            total += b;
        }
        return total;
    }

    public static int getTotalTuplesIngested() {
        int total = 0;
        for (int t : tuplesPerWindow.values()) {
            total += t;
        }
        return total;
    }
}
