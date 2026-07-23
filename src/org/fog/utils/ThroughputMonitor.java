package org.fog.utils;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Tracks processing throughput: RAW_DATA tuples that finish executing on a
 * processingModule instance (the ELT/ETL stage), counted at completion time via
 * FogDevice.checkCloudletCompletion. This is the output-side counterpart to
 * IngestionMonitor (which counts arrivals at the same stage); the difference
 * between ingestion and throughput at the processing stage is the backlog/saturation.
 *
 * A fog/cloud layer split is tracked so a single run is self-documenting about which
 * tier did the processing (gateways in Fog-based, cloud in Cloud-Only) - and so that
 * any placement leak (processingModule running where it shouldn't) is immediately visible.
 *
 * Global/static like NetworkUsageMonitor and IngestionMonitor - one simulation run per
 * JVM invocation, no reset needed. Deduplicated by cloudletId for safety/consistency
 * with IngestionMonitor, though a cloudlet normally finishes execution exactly once.
 */
public class ThroughputMonitor {

    public static final double WINDOW_SIZE = 100.0; // seconds

    // Time series (total processing throughput across both layers)
    private static Map<Integer, Double> bytesPerWindow = new HashMap<Integer, Double>();
    private static Map<Integer, Integer> tuplesPerWindow = new HashMap<Integer, Integer>();

    // Layer-split aggregates
    private static double fogTuples = 0;
    private static double fogBytes = 0;
    private static double cloudTuples = 0;
    private static double cloudBytes = 0;

    private static Set<Integer> countedCloudletIds = new HashSet<Integer>();

    public static void recordThroughput(int cloudletId, double simTime, double bytes, boolean onCloud) {
        if (!countedCloudletIds.add(cloudletId)) {
            return; // already counted this exact tuple completion
        }
        int window = (int) (simTime / WINDOW_SIZE);
        Double currentBytes = bytesPerWindow.get(window);
        bytesPerWindow.put(window, (currentBytes != null ? currentBytes : 0.0) + bytes);
        Integer currentCount = tuplesPerWindow.get(window);
        tuplesPerWindow.put(window, (currentCount != null ? currentCount : 0) + 1);

        if (onCloud) {
            cloudTuples += 1;
            cloudBytes += bytes;
        } else {
            fogTuples += 1;
            fogBytes += bytes;
        }
    }

    public static Map<Integer, Double> getBytesPerWindow() {
        return new TreeMap<Integer, Double>(bytesPerWindow);
    }

    public static Map<Integer, Integer> getTuplesPerWindow() {
        return new TreeMap<Integer, Integer>(tuplesPerWindow);
    }

    public static double getTotalBytesProcessed() {
        return fogBytes + cloudBytes;
    }

    public static int getTotalTuplesProcessed() {
        return (int) (fogTuples + cloudTuples);
    }

    public static int getFogTuplesProcessed() {
        return (int) fogTuples;
    }

    public static int getCloudTuplesProcessed() {
        return (int) cloudTuples;
    }

    public static double getFogBytesProcessed() {
        return fogBytes;
    }

    public static double getCloudBytesProcessed() {
        return cloudBytes;
    }
}
