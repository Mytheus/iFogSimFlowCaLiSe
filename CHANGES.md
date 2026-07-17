# Modifications to iFogSim — Bus Monitoring / Fog-Cloud Offload Study

This fork of [iFogSim](https://github.com/Cloudslab/iFogSim) adds a Curitiba/Melbourne
bus-monitoring scenario used to compare data-offload strategies between the Fog and
Cloud tiers: **immediate**, **time-periodic**, and **volume-threshold buffered**
transmission, each combined with a **Fog+Cloud** (edge processing) or **Cloud-Only**
(centralized processing) placement mode.

This document consolidates ~20 working notes accumulated during development
(Nov–Dec 2025) into a single reference of what changed, why, and what was learned.

## New scenario files

- [`src/org/fog/test/perfeval/FogOnlyBusScenario.java`](src/org/fog/test/perfeval/FogOnlyBusScenario.java)
  — periodic (time-based) fog→cloud transmission. Buses feed sensor data to gateway
  devices; a `processingModule` on the gateway aggregates it and forwards to
  `storageModule` on the cloud on a fixed interval (`SEND_INTERVAL`).
- [`src/org/fog/test/perfeval/FogOnlyBusBufferScenario.java`](src/org/fog/test/perfeval/FogOnlyBusBufferScenario.java)
  — volume-threshold buffering. Same topology, but gateways accumulate tuples until a
  `BUFFER_THRESHOLD` fraction of local storage capacity is filled, then flush a single
  batched tuple to the cloud. Also exposes the `CLOUD_ONLY` flag (see below).
- [`src/org/fog/placement/FogDeviceVmAllocationPolicy.java`](src/org/fog/placement/FogDeviceVmAllocationPolicy.java)
  — new allocation policy required by the scenarios above; includes a fix casting
  `HostEntity` to `Host` in its constructor (compilation error under this fork's
  CloudSim version).

Both scenarios support a `CLOUD_ONLY` static flag: when `true`, all processing moves to
the cloud (gateways only forward `RAW_DATA`/`RAW_DATA_BATCH`); when `false` (default),
gateways run `processingModule` and only send processed batches upward. This gives a
Fog+Cloud vs. Cloud-Only baseline for every experiment.

## Core engine changes

- **[`src/org/fog/entities/FogDevice.java`](src/org/fog/entities/FogDevice.java)**
  — the bulk of the new logic:
  - Tuple buffering: `useBuffer`, `bufferThreshold`, `tupleBuffer`, `bufferTuple()`,
    `checkFlush()`, `sendBufferedTuples()` — accumulates tuples and flushes them as a
    single aggregated `PROCESSED_DATA_BATCH`/`RAW_DATA_BATCH` tuple once the threshold
    (a fraction of device storage) is reached.
  - Time-based flush: `flushInterval`, `lastFlushTime` — alternative periodic-flush path
    used by `FogOnlyBusScenario`, hooked into `processTupleArrival`.
  - Movement-cost metrics: `totalDataSentToCloud`, `totalTransmissionTimeToCloud`,
    `totalEnergyConsumedForCloudTransmission`, accumulated in `sendUpFreeLink()` whenever
    a batch tuple is sent to the cloud parent. Combined as
    `movementCost = w1*energy + w2*transmissionTime + w3*bytesSent` (`w1=1.0, w2=1.0,
    w3=0.001`).
  - Tiered storage cost: hot data (processed, frequently accessed) costed at a higher
    rate ($0.005) than cold data (raw, archival, $0.001), added to the final cost report.
  - Bug fix: batch tuples created in `sendBufferedTuples` weren't inheriting `userId`
    from the tuples they aggregated, causing a `NullPointerException` in
    `Datacenter.processCloudletSubmit` (`host.getGuest(vmId, -1)` → null). Fixed by
    `batchTuple.setUserId(first.getUserId())`.
- **[`src/org/fog/entities/Tuple.java`](src/org/fog/entities/Tuple.java)**
  — added `isBuffered` flag to prevent already-locally-processed tuples from being
  re-buffered into an infinite loop.
- **[`src/org/fog/application/Application.java`](src/org/fog/application/Application.java)**
  — supports the periodic/batch `AppEdge` wiring used by the scenarios.
- **[`src/org/fog/utils/FogEvents.java`](src/org/fog/utils/FogEvents.java)**
  — added `METRICS_PRINT` event, scheduled mid-simulation so metrics are captured
  reliably even if the shutdown path is skipped.
- **[`src/org/fog/placement/MobilityController.java`](src/org/fog/placement/MobilityController.java)**
  — calls `CloudSim.abruptallyTerminate()` on `STOP_SIMULATION` to force the event loop
  to break; without this, self-scheduling periodic/buffer-flush events kept the
  simulation running indefinitely.
- **[`src/org/fog/placement/ModulePlacementMobileEdgewards.java`](src/org/fog/placement/ModulePlacementMobileEdgewards.java)**
  — defensive null checks in module mapping/migration (`shiftModuleNorth`,
  `placeModulesInPath`, etc.). Unguarded `Integer` → `int` unboxing of missing map
  entries was throwing `NullPointerException` once the bus count scaled up (50 → 150
  buses).
- **[`src/org/cloudbus/cloudsim/HostDynamicWorkload.java`](src/org/cloudbus/cloudsim/HostDynamicWorkload.java)**
  — guarded a log statement that dereferenced `vm.getHost()` without a null check.
- **[`src/org/cloudbus/cloudsim/Datacenter.java`](src/org/cloudbus/cloudsim/Datacenter.java)**
  — debug instrumentation added while chasing the `userId` bug above (cleaned up after
  the fix landed).
- **[`src/org/fog/mobilitydata/DataParser.java`](src/org/fog/mobilitydata/DataParser.java)**,
  **[`src/org/fog/mobilitydata/References.java`](src/org/fog/mobilitydata/References.java)**
  — mobility dataset parsing adjustments to support the bus scenario's input CSVs.

## Key experimental findings

Simulations used 50–150 simulated buses over ~2000s, comparing Fog+Cloud vs.
Cloud-Only, and periodic vs. threshold-buffered offload:

- **Buffering vs. no buffering**: batching data before sending to the cloud cuts cloud
  energy consumption by ~85–91% and reduces movement cost by 15–25%, because the cloud
  spends far less time active/receiving. Gains taper off past a 30–50% storage
  threshold (diminishing returns).
- **Buffer vs. periodic (time-based) flush**: for a comparable interval, threshold-based
  buffering beats periodic flushing on cloud energy savings, because periodic flush
  still forwards each processed result immediately after computing it ("pass-through"),
  denying the cloud long idle periods. Buffering delays *both* the raw-data intake and
  the processed-data egress, maximizing cloud idle/deep-sleep time.
- **Fog+Cloud vs. Cloud-Only**: Fog+Cloud is consistently cheaper (10x+ lower cloud
  processing cost) and uses ~10x less network bandwidth, since it forwards small
  processed results instead of raw sensor data. Cloud-Only can have *lower total energy*
  at very low buffer thresholds (edge devices doing no processing), but that advantage
  disappears once buffering is enabled, where Fog+Cloud wins on every metric.
- Two configuration bugs materially affected early results and were fixed:
  gateway compute capacity (`MIPS`) being too low caused unwanted processing
  offload to the cloud (raised 8,000 → 50,000 MIPS), and a nonzero cloud
  `idlePower` masked energy savings from buffering (set to 0W to model on-demand/
  serverless cloud billing).

## External data dependency

The bus scenarios read per-bus mobility traces from `dataset/bus_data/` (~2,200 CSV
files, ~200MB) and `dataset/edgeResources_bus.csv`. These are **not committed** to keep
the repo small — they must be supplied/regenerated separately before running
`FogOnlyBusScenario` or `FogOnlyBusBufferScenario`. Everything else under `dataset/`
(the stock melbCBD resource/mobility files) is committed and unaffected.

## Running a scenario

```bash
javac -d src -cp "jars/*;jars/commons-math3-3.5/*" -sourcepath src src/org/fog/test/perfeval/FogOnlyBusBufferScenario.java
java -cp "jars/*;jars/commons-math3-3.5/*;src" org.fog.test.perfeval.FogOnlyBusBufferScenario
```

Key parameters live at the top of each scenario file: `numberOfMobileUser` (bus count),
`BUFFER_THRESHOLD` / `SEND_INTERVAL`, `CLOUD_ONLY`, and gateway/cloud device MIPS and
`idlePower`.

## Known limitations / possible next steps

- The congestion metric is a simple sum of transmission times, not an overlap-aware
  (sweep-line) congestion measure.
- Cost weights (`w1`, `w2`, `w3`) in the movement-cost formula are hardcoded.
- No priority/QoS path for latency-sensitive tuples to bypass the buffer.
- Buffer flush is purely volume- or time-triggered; a hybrid (whichever comes first)
  was not implemented.
