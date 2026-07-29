package org.fog.test.perfeval;

import org.cloudbus.cloudsim.Host;
import org.cloudbus.cloudsim.Log;
import org.cloudbus.cloudsim.Pe;
import org.cloudbus.cloudsim.Storage;
import org.cloudbus.cloudsim.core.CloudSim;
import org.cloudbus.cloudsim.power.PowerHost;
import org.cloudbus.cloudsim.provisioners.RamProvisionerSimple;
import org.cloudbus.cloudsim.sdn.overbooking.BwProvisionerOverbooking;
import org.cloudbus.cloudsim.sdn.overbooking.PeProvisionerOverbooking;
import org.fog.application.AppEdge;
import org.fog.application.AppLoop;
import org.fog.application.Application;
import org.fog.application.selectivity.FractionalSelectivity;
import org.fog.entities.*;
import org.fog.mobilitydata.DataParser;
import org.fog.mobilitydata.References;
import org.fog.placement.LocationHandler;
import org.fog.placement.MobilityController;
import org.fog.placement.ModuleMapping;
import org.fog.placement.ModulePlacementMobileEdgewards;
import org.fog.policy.AppModuleAllocationPolicy;
import org.fog.scheduler.StreamOperatorScheduler;
import org.fog.utils.Config;
import org.fog.utils.FogLinearPowerModel;
import org.fog.utils.FogEvents;
import org.fog.utils.FogUtils;
import org.fog.utils.IngestionMonitor;
import org.fog.utils.ThroughputMonitor;
import org.fog.utils.TimeKeeper;
import org.fog.utils.distribution.DeterministicDistribution;

import java.io.IOException;
import java.util.*;


public class FogOnlyBusScenario {
	static List<FogDevice> fogDevices = new ArrayList<FogDevice>();
	static List<Sensor> sensors = new ArrayList<Sensor>();
	static List<Actuator> actuators = new ArrayList<Actuator>(); //Talvez fique de fora	
	static Map<Integer, Integer> userMobilityPattern = new HashMap<Integer, Integer>();
	static LocationHandler locator;
	
	static boolean CLOUD = false;
    
    // Simulation Mode: false = Fog+Cloud (Default), true = Cloud Only
    private static boolean CLOUD_ONLY = false;


	static double SENSOR_TRANSMISSION_TIME = 5; //ms
	static int numberOfMobileUser = 150; //Number of buses
	static double SEND_INTERVAL = 120; // Intervalo de envio periódico para a nuvem
	
	public static void main(String[] args) {
		Log.printLine("Starting Curitiba bus monitoring scenario");

		if (args.length >= 2) {
			try {
				SEND_INTERVAL = Double.parseDouble(args[0]);
				CLOUD_ONLY = Boolean.parseBoolean(args[1]);
				System.out.println("Arguments parsed: SEND_INTERVAL=" + SEND_INTERVAL + ", CLOUD_ONLY=" + CLOUD_ONLY);
			} catch (NumberFormatException e) {
				System.err.println("Error parsing arguments. Using defaults.");
			}
		}
		
		try {
			Log.disable();
			//Config padrão inicial do cloudsim
			int num_user = 1;
			Calendar calendar = Calendar.getInstance();
			boolean trace_flag = false;
			
			CloudSim.init(num_user, calendar, trace_flag);
			
			//Aplicação que vai rodar na topologia
			String appId = "Bus Monitoring";
			//Fog devices management
			FogBroker broker = new FogBroker("broker");
			//Criação da aplicação
			Application application = createApplication(appId, broker.getId());
			application.setUserId(broker.getId());
			
			//Configuração do localizador para o serviço de mobilidade
			DataParser dataObject = new DataParser();
			locator = new LocationHandler(dataObject);
			//caminho para o dataset EXEMPLO: "./dataset/usersLocation-melbCBD_";
			String datasetReference = References.dataset_bus;
			
			//Função para criar o fog node do onibus (incluindo sensor)
			createMobileUser(broker.getId(), appId, datasetReference);
			//Função para criar os fog devices (vão nos pontos de onibus)
			createFogDevices(broker.getId(), appId);
			
			
			
			//Mapeamento de módulos (Módulos da aplicação, serviços) na topologia
			ModuleMapping moduleMapping = ModuleMapping.createModuleMapping();
			//aplicando o módulo de armazenamento especificamente na cloud
			moduleMapping.addModuleToDevice("storageModule", "cloud");
			moduleMapping.addModuleToDevice("cloudProcessingModule", "cloud"); // Mapeando o novo módulo para a cloud
			
			if (CLOUD_ONLY) {
			    // Cloud Only Mode: Processing happens on Cloud
			    moduleMapping.addModuleToDevice("processingModule", "cloud");
			} else {
			    // Fog+Cloud Mode: Processing happens on Gateways
    			for (FogDevice device : fogDevices) {
    				if(device.getName().startsWith("gateway")) {
    					moduleMapping.addModuleToDevice("processingModule", device.getName());
    				}
    			}
			}

			for (FogDevice device : fogDevices) {
				if(device.getName().startsWith("bus")) {
					moduleMapping.addModuleToDevice("clientModule", device.getName());
				}
			}
			
			//Controlador geral da simulação especializado em mobilidade
			MobilityController controller = new MobilityController("master-controller", fogDevices, sensors, actuators, locator);
			
			System.out.println("Submitting application to controller...");
			//submete aplicação ao controller com a política de posicionamento de módulos baseada na mobilidade
			controller.submitApplication(application, (new ModulePlacementMobileEdgewards(fogDevices, sensors, actuators, application, moduleMapping)));
			System.out.println("Application submitted.");
			
			//Inicia cronometro da simulação
			TimeKeeper.getInstance().setSimulationStartTime(Calendar.getInstance().getTimeInMillis());

			// Agendamento de eventos internos para impressão de métricas durante a simulação
			int cloudId = -1;
			for(FogDevice d : fogDevices) {
				if("cloud".equals(d.getName())) { cloudId = d.getId(); break; }
			}
			if(cloudId != -1) {
				// Primeiro snapshot em t=1000, segundo perto do final (t=1950)
				CloudSim.send(cloudId, cloudId, 1000.0, FogEvents.METRICS_PRINT, null);
				CloudSim.send(cloudId, cloudId, 1950.0, FogEvents.METRICS_PRINT, null);
				System.out.println("[SCHEDULER] METRICS_PRINT events scheduled at 1000.0 and 1950.0 for cloud device id=" + cloudId);
			} else {
				System.out.println("[SCHEDULER][WARN] Cloud device not found; metrics events not scheduled.");
			}

			System.out.println("Starting CloudSim simulation...");
			CloudSim.startSimulation();
			System.out.println("CloudSim simulation finished.");
			
			CloudSim.stopSimulation();
			
			Log.printLine("Fim da simulação!");
			printMetrics();
		} catch(Throwable e) {
			e.printStackTrace();
			Log.printLine("Error during main execution: " + e.getMessage());
		}
	}
	
	private static void createMobileUser(int userId, String appId, String datasetReference) throws IOException {
		
		//Indicando que todos os usuários irão usar mobilidade direcional
		for (int id = 1; id <= numberOfMobileUser; id++) {
			userMobilityPattern.put(id, References.DIRECTIONAL_MOBILITY);
		}
		//Envia junto com a referência do dataset
		locator.parseUserInfo(userMobilityPattern, datasetReference);
		//pga os ids dos usuários mobile no locator 
		List<String> mobileUserDataIds = locator.getMobileUserDataId();
		
		for (int i = 0; i < numberOfMobileUser; i++) {
			//Cria fog devices representando os dispositivos móveis.
			FogDevice mobile = addMobile("bus_" + i, userId, appId, References.NOT_SET);
			mobile.setUplinkLatency(2); //ms
			//Relaciona registro de mobilidade com instância do dispositivo móvel
			locator.linkDataWithInstance(mobile.getId(), mobileUserDataIds.get(i));
			//Adiciona o dispositivo móvel à lista de fog devices
			fogDevices.add(mobile);
		}
	}
	
	private static FogDevice addMobile(String name, int userId, String appId, int parentId) {
		long mips = 2000; //million instructions per second -> capacidade computacional de processamento
		int ram = 4096; // Memória RAM
		long upBw = 50; // Largura de banda upload
		long downBw = 100; // Largura de banda download
		double ratePerMips = 0; // custo por uso de MIPS
		double busyPower = 15; // Watts -> consumo energético ocupado
		double idlePower = 8; // Watts -> consumo energético parado
		//Cria fog device para o mobile
		FogDevice mobile = createFogDevice( name, mips, ram, upBw, downBw, ratePerMips, busyPower, idlePower);
		// Adiciona o nó pai
		mobile.setParentId(parentId);
		mobile.setUplinkLatency(15);
		//Cria e adiciona o sensor desse mobile
		Sensor mobileSensor = new Sensor("sensor-" + name, "M-SENSOR", userId, appId, new DeterministicDistribution(SENSOR_TRANSMISSION_TIME));
		sensors.add(mobileSensor);
		//Cria e adiciona o actuator desse mobile
		Actuator mobileDisplay = new Actuator("actuator-" + name, userId, appId, "M-DISPLAY");
        actuators.add(mobileDisplay);
        //Determina o mobile como gateway do sensor
        mobileSensor.setGatewayDeviceId(mobile.getId());
        mobileSensor.setLatency(2.0); //Latência entre sensores e o dispositivo móvel, em ms
        //Deyermina o mobile como gateway do actuator
        mobileDisplay.setGatewayDeviceId(mobile.getId());
        mobileDisplay.setLatency(1.0);
        
        return mobile;
	}

	private static void createFogDevices(int userId, String appId) throws NumberFormatException, IOException {
		
		//Lê csv de localizações de recursos na rede
		locator.parseResourceInfo();
		
		//Basicamente "se só tiver um recurso no nivel de cloud"
		if (locator.getLevelWiseResources(locator.getLevelID("Cloud")).size() == 1) {
			long mips = 128000; //million instructions per second -> capacidade computacional de processamento
			int ram = 131072; // Memória RAM
			long upBw = 10000; // Largura de banda upload
			long downBw = 10000; // Largura de banda download
			double ratePerMips = 0.001; // custo por uso de MIPS
			double busyPower = 3500; // Watts -> consumo energético ocupado
			double idlePower = 0; // Watts -> consumo energético parado
			FogDevice cloud = createFogDevice("cloud", mips, ram, upBw, downBw, ratePerMips, busyPower, idlePower);
			//Sem nó pai
			cloud.setParentId(References.NOT_SET);
			//Relacionando fog com recursos de localização
			locator.linkDataWithInstance(cloud.getId(), locator.getLevelWiseResources(locator.getLevelID("Cloud")).get(0));
			fogDevices.add(cloud);
		
			for (int i = 0; i < locator.getLevelWiseResources(locator.getLevelID("Gateway")).size(); i++) {

				long g_mips = 50000; //million instructions per second -> Increased to match Buffer scenario and prevent forced offloading
				int g_ram = 8192; // Memória RAM
				long g_upBw = 1000; // Largura de banda upload
				long g_downBw = 1000; // Largura de banda download
				double g_ratePerMips = 0.0; // custo por uso de MIPS
				double g_busyPower = 45; // Watts -> consumo energético ocupado
				double g_idlePower = 25; // Watts -> consumo energético parado
                FogDevice gateway = createFogDevice("gateway_" + i,  g_mips, g_ram, g_upBw, g_downBw, g_ratePerMips, g_busyPower, g_idlePower);
                locator.linkDataWithInstance(gateway.getId(), locator.getLevelWiseResources(locator.getLevelID("Gateway")).get(i));
                gateway.setParentId(locator.determineParent(gateway.getId(), References.SETUP_TIME));
                gateway.setUplinkLatency(10);
                gateway.setFlushInterval(SEND_INTERVAL); // Set the flush interval for buffering
                fogDevices.add(gateway);
            }
		}
		
	}
	
	private static FogDevice createFogDevice(String nodeName, long mips,
            int ram, long upBw, long downBw, double ratePerMips, double busyPower, double idlePower) {
		
		List<Pe> peList = new ArrayList<Pe>();
		
		peList.add(new Pe(0, new PeProvisionerOverbooking(mips)));
		
		int hostId = FogUtils.generateEntityId();
		
		long storage = 500000000;
		int bw = 10000;
		
		PowerHost host = new PowerHost(
				hostId,
				new RamProvisionerSimple(ram),
				new BwProvisionerOverbooking(bw),
				storage,
				peList,
				new StreamOperatorScheduler(peList),
				new FogLinearPowerModel(busyPower, idlePower)
		);
		List<Host> hostList = new ArrayList<Host>();
        hostList.add(host);
        
        String arch = "x86"; // system architecture
        String os = "Linux"; // operating system
        String vmm = "Xen";
        double time_zone = 10.0; // time zone this resource located
        double cost = 1.0; // the cost of using processing in this resource
        double costPerMem = 0.05; // the cost of using memory in this resource
        double costPerStorage = 0.001; // the cost of using storage in this
        // resource
        double costPerBw = 0.0; // the cost of using bw in this resource
        LinkedList<Storage> storageList = new LinkedList<Storage>(); // we are not adding SAN
        // devices by now
        
        FogDeviceCharacteristics characteristics = new FogDeviceCharacteristics(
        		arch, os, vmm, host, time_zone, cost, costPerMem, costPerStorage, costPerBw);
        
        FogDevice fogdevice = null;
        
        try {
        	fogdevice = new FogDevice(nodeName, characteristics,
        			new AppModuleAllocationPolicy(hostList), storageList, 10/*scheduling interval */, upBw, downBw, 0 /*uplink latency*/, ratePerMips);
        } catch (Exception e) {
        	e.printStackTrace();
        }
        
        return fogdevice;
		
	}
	
	
	
	private static Application createApplication(String appId, int userId) {
		
		//Cria um modelo de aplicação vazio, como uma DAG vazia
		Application application = Application.createApplication(appId, userId);
		
		//Adicionamos os AppModules (vértices)
		application.addAppModule("clientModule", 512); //módulo e ram do módulo
		application.addAppModule("processingModule", 1024);
		application.addAppModule("cloudProcessingModule", 512); // Novo módulo de processamento leve na cloud
		application.addAppModule("storageModule", 2048);
		
		//Adicionamos as conexões entre módulos (arestas)
		//(source, destination, tupleCpuLength, tupleNwLength, tupleType, direction, edgeType)
		application.addAppEdge("M-SENSOR", "clientModule", 2000, 100, "M-SENSOR", Tuple.UP, AppEdge.SENSOR);
		application.addAppEdge("clientModule", "processingModule", 5000, 200, "RAW_DATA", Tuple.UP, AppEdge.MODULE);
		
		// Alterado: processingModule envia para cloudProcessingModule em vez de storageModule
		application.addAppEdge("processingModule", "cloudProcessingModule", 3000, 150, "PROCESSED_DATA", Tuple.UP, AppEdge.MODULE);
		
		// Nova aresta: Processamento leve (500 MIPS) antes de armazenar
		application.addAppEdge("cloudProcessingModule", "storageModule", 500, 500, "CLOUD_STORAGE_DATA", Tuple.UP, AppEdge.MODULE);

		application.addAppEdge("processingModule", "clientModule", 1000, 500, "ACTION_COMMAND", Tuple.DOWN, AppEdge.MODULE);
		application.addAppEdge("clientModule", "M-DISPLAY", 500, 200, "ACTUATION_SIGNAL", Tuple.DOWN, AppEdge.ACTUATOR);
		
		//Definindo relacionamentos input-output da aplicação
		
		application.addTupleMapping("clientModule", "M-SENSOR", "RAW_DATA", new FractionalSelectivity(1.0));
		application.addTupleMapping("processingModule", "RAW_DATA", "PROCESSED_DATA", new FractionalSelectivity(0.8));
		application.addTupleMapping("processingModule", "RAW_DATA", "ACTION_COMMAND", new FractionalSelectivity(0.1));
		
		// Novo mapeamento: Recebe PROCESSED_DATA e gera CLOUD_STORAGE_DATA
		application.addTupleMapping("cloudProcessingModule", "PROCESSED_DATA", "CLOUD_STORAGE_DATA", new FractionalSelectivity(1.0));

		application.addTupleMapping("clientModule", "ACTION_COMMAND", "ACTUATION_SIGNAL", new FractionalSelectivity(1.0));
		
		// Loop principal: monitoramento contínuo
	    /*final AppLoop monitoringLoop = new AppLoop(Arrays.asList(
	        "M-SENSOR", "clientModule", "processingModule", "storageModule"
	    ));*/
	    
	    // Loop de atuação: resposta rápida a eventos
	    final AppLoop actuationLoop = new AppLoop(Arrays.asList(
	        "M-SENSOR", "clientModule", "processingModule", "clientModule", "M-DISPLAY"
	    ));
	    
	    application.setLoops(Arrays.asList(actuationLoop));
		
		return application;
	}

	public static void printMetrics() {
		Log.enable();
		System.out.println("======================================================================");
		System.out.println("                          METRICS ANALYSIS                          ");
		System.out.println("======================================================================");

		double totalMovementCost = 0;
		double totalSystemCongestionTime = 0;
		
		// Weights for the Movement Cost formula
		double w1 = 1.0; // Energy weight
		double w2 = 1.0; // Transmission time weight
		double w3 = 0.001; // Network cost weight (e.g., $0.001 per byte)

		List<double[]> allTransmissionIntervals = new ArrayList<>();

		for (FogDevice device : fogDevices) {
			if (device.getName().startsWith("gateway")) {
				double dataSent = device.getTotalDataSentToCloud();
				if (dataSent > 0) {
					double transmissionTime = device.getTotalTransmissionTimeToCloud();
					double energyConsumed = device.getTotalEnergyConsumedForCloudTransmission();
					double networkCost = dataSent * w3;

					double movementCost = (w1 * energyConsumed) + (w2 * transmissionTime) + networkCost;
					totalMovementCost += movementCost;

					System.out.println("----------------------------------------------------------------------");
					System.out.println("Metrics for Fog Node: " + device.getName());
					System.out.println("----------------------------------------------------------------------");
					System.out.printf("Total Data Sent to Cloud: %.2f bytes\n", dataSent);
					System.out.printf("Total Transmission Time to Cloud: %.2f s\n", transmissionTime);
					System.out.printf("Energy Consumed for Cloud Transmission: %.2f W*sec\n", energyConsumed);
					System.out.printf("Individual Movement Cost: %.2f\n", movementCost);
					
					// Collect transmission intervals for congestion analysis
					// This is a simplified approach. For a precise calculation, we would need to store each transmission's start and end time.
                    // The current FogDevice implementation aggregates the total time, so we'll use that as an approximation.
                    // A more detailed implementation would require modifying FogDevice to store a list of intervals.
                    // For now, we assume transmissions are spread out over the simulation for this device.
				}
			}
		}

		// A simple congestion metric: sum of all transmission times.
        // A higher value suggests more network usage, which can lead to congestion.
        // A more advanced metric would analyze overlapping transmission intervals.
        for (FogDevice device : fogDevices) {
            if (device.getName().startsWith("gateway")) {
                totalSystemCongestionTime += device.getTotalTransmissionTimeToCloud();
            }
        }


		System.out.println("\n======================================================================");
		System.out.println("                           OVERALL METRICS                          ");
		System.out.println("======================================================================");
		System.out.printf("Total System Movement Cost: %.2f\n", totalMovementCost);
		System.out.printf("System Congestion Metric (Sum of Transmission Times): %.2f s\n", totalSystemCongestionTime);
		
		// New Metrics: Energy, Processing Cost, Network Usage
		double cloudEnergy = 0;
		double fogEnergy = 0;
		double totalEnergy = 0;

		double cloudProcessingCost = 0;
		double fogProcessingCost = 0;
		double totalProcessingCost = 0;
		
		for(FogDevice device : fogDevices){
			if(device.getName().equals("cloud")){
				cloudEnergy += device.getEnergyConsumption();
				cloudProcessingCost += device.getTotalCost();
			} else {
				fogEnergy += device.getEnergyConsumption();
				fogProcessingCost += device.getTotalCost();
			}
			totalEnergy += device.getEnergyConsumption();
			totalProcessingCost += device.getTotalCost();
		}
		
		System.out.println("----------------------------------------------------------------------");
		System.out.println("                        LAYER-WISE BREAKDOWN                          ");
		System.out.println("----------------------------------------------------------------------");
		System.out.println("ENERGY CONSUMPTION:");
		System.out.printf("  Cloud   : %.2f W*sec\n", cloudEnergy);
		System.out.printf("  Fog     : %.2f W*sec\n", fogEnergy);
		System.out.printf("  Total   : %.2f W*sec\n", totalEnergy);
		
		System.out.println("\nPROCESSING COST:");
		System.out.printf("  Cloud   : %.2f\n", cloudProcessingCost);
		System.out.printf("  Fog     : %.2f\n", fogProcessingCost);
		System.out.printf("  Total   : %.2f\n", totalProcessingCost);
		
		System.out.println("\nNETWORK USAGE (Approximate):");
		// Using NetworkUsageMonitor for global, and our custom tracker for Fog->Cloud
		double totalNetworkUsage = org.fog.utils.NetworkUsageMonitor.getNetworkUsage();
		
		double totalFogToCloudData = 0;
		for (FogDevice device : fogDevices) {
			if (device.getName().startsWith("gateway")) {
				totalFogToCloudData += device.getTotalDataSentToCloud();
			}
		}
		System.out.printf("  Fog->Cloud Upload : %.2f bytes\n", totalFogToCloudData);
		System.out.printf("  Total Network Usage: %.2f bytes (Global Monitor)\n", totalNetworkUsage);
		
        // --- NEW: Tiered Storage Output ---
        double tieredStorageCost = 0;
        double hotData = 0;
        double coldData = 0;
        
        for(FogDevice device : fogDevices){
            if(device.getName().equals("cloud")){
                tieredStorageCost = device.getTieredStorageCost();
                hotData = device.getTotalHotDataStorage();
                coldData = device.getTotalColdDataStorage();
                break;
            }
        }
        
        System.out.println("\nTIERED STORAGE ANALYSIS (CLOUD):");
        System.out.printf("  Hot Data (Processed): %.2f bytes\n", hotData);
        System.out.printf("  Cold Data (Raw)     : %.2f bytes\n", coldData);
        System.out.printf("  Total Storage Cost  : %.4f\n", tieredStorageCost);
        // ----------------------------------

        // --- NEW: End-to-end latency distribution (actuation loop) ---
        System.out.println("\nLATENCY DISTRIBUTION (END-TO-END ACTUATION LOOP):");
        Map<String, Double> primaryLatencyStats = null;
        for (Integer loopId : TimeKeeper.getInstance().getLoopIdToDelays().keySet()) {
            Map<String, Double> loopStats = TimeKeeper.getInstance().getLoopLatencyStats(loopId);
            if (loopStats.isEmpty()) {
                continue;
            }
            if (primaryLatencyStats == null) {
                primaryLatencyStats = loopStats;
            }
            System.out.printf("  Loop #%d (n=%.0f): mean=%.2f s, stddev=%.2f s, min=%.2f s, p50=%.2f s, p90=%.2f s, p95=%.2f s, p99=%.2f s, max=%.2f s\n",
                    loopId, loopStats.get("count"), loopStats.get("mean"), loopStats.get("stddev"),
                    loopStats.get("min"), loopStats.get("p50"), loopStats.get("p90"), loopStats.get("p95"),
                    loopStats.get("p99"), loopStats.get("max"));
        }
        if (primaryLatencyStats == null) {
            System.out.println("  No completed actuation-loop tuples recorded.");
            primaryLatencyStats = new HashMap<>();
        }
        // ----------------------------------

        // --- NEW: Data ingestion (aggregate + time series) ---
        double totalBytesIngested = IngestionMonitor.getTotalBytesIngested();
        int totalTuplesIngested = IngestionMonitor.getTotalTuplesIngested();
        double avgIngestionRateBps = totalBytesIngested / Config.MAX_SIMULATION_TIME;

        System.out.println("\nDATA INGESTION ANALYSIS (RAW_DATA arriving at processingModule):");
        System.out.printf("  Total Bytes Ingested : %.2f bytes\n", totalBytesIngested);
        System.out.printf("  Total Tuples Ingested: %d\n", totalTuplesIngested);
        System.out.printf("  Average Ingestion Rate: %.2f bytes/s\n", avgIngestionRateBps);

        System.out.println("  Time series (window = " + IngestionMonitor.WINDOW_SIZE + "s):");
        Map<Integer, Double> bytesPerWindow = IngestionMonitor.getBytesPerWindow();
        Map<Integer, Integer> tuplesPerWindow = IngestionMonitor.getTuplesPerWindow();
        for (Integer window : bytesPerWindow.keySet()) {
            double windowStart = window * IngestionMonitor.WINDOW_SIZE;
            double windowEnd = windowStart + IngestionMonitor.WINDOW_SIZE;
            double windowBytes = bytesPerWindow.get(window);
            int windowTuples = tuplesPerWindow.get(window);
            System.out.printf("    [%.0f-%.0fs]: %.2f bytes, %d tuples\n", windowStart, windowEnd, windowBytes, windowTuples);
            System.out.println("INGESTION_TS:" + SEND_INTERVAL + "," + CLOUD_ONLY + "," + window + "," +
                    String.format(Locale.US, "%.1f", windowStart) + "," +
                    String.format(Locale.US, "%.1f", windowEnd) + "," +
                    String.format(Locale.US, "%.2f", windowBytes) + "," +
                    windowTuples);
        }
        // ----------------------------------

        // --- NEW: Processing throughput (aggregate + fog/cloud split + time series) ---
        double totalBytesProcessed = ThroughputMonitor.getTotalBytesProcessed();
        int totalTuplesProcessed = ThroughputMonitor.getTotalTuplesProcessed();
        int fogTuplesProcessed = ThroughputMonitor.getFogTuplesProcessed();
        int cloudTuplesProcessed = ThroughputMonitor.getCloudTuplesProcessed();
        double avgThroughputRateBps = totalBytesProcessed / Config.MAX_SIMULATION_TIME;

        System.out.println("\nPROCESSING THROUGHPUT ANALYSIS (RAW_DATA completed at processingModule):");
        System.out.printf("  Total Bytes Processed : %.2f bytes\n", totalBytesProcessed);
        System.out.printf("  Total Tuples Processed: %d\n", totalTuplesProcessed);
        System.out.printf("  Fog-tier Tuples       : %d\n", fogTuplesProcessed);
        System.out.printf("  Cloud-tier Tuples     : %d\n", cloudTuplesProcessed);
        System.out.printf("  Average Throughput Rate: %.2f bytes/s\n", avgThroughputRateBps);
        System.out.printf("  Backlog vs Ingestion  : %d tuples (ingested but not yet processed)\n",
                totalTuplesIngested - totalTuplesProcessed);

        System.out.println("  Time series (window = " + ThroughputMonitor.WINDOW_SIZE + "s):");
        Map<Integer, Double> tpBytesPerWindow = ThroughputMonitor.getBytesPerWindow();
        Map<Integer, Integer> tpTuplesPerWindow = ThroughputMonitor.getTuplesPerWindow();
        for (Integer window : tpBytesPerWindow.keySet()) {
            double windowStart = window * ThroughputMonitor.WINDOW_SIZE;
            double windowEnd = windowStart + ThroughputMonitor.WINDOW_SIZE;
            double windowBytes = tpBytesPerWindow.get(window);
            int windowTuples = tpTuplesPerWindow.get(window);
            System.out.printf("    [%.0f-%.0fs]: %.2f bytes, %d tuples\n", windowStart, windowEnd, windowBytes, windowTuples);
            System.out.println("THROUGHPUT_TS:" + SEND_INTERVAL + "," + CLOUD_ONLY + "," + window + "," +
                    String.format(Locale.US, "%.1f", windowStart) + "," +
                    String.format(Locale.US, "%.1f", windowEnd) + "," +
                    String.format(Locale.US, "%.2f", windowBytes) + "," +
                    windowTuples);
        }
        // ----------------------------------

		System.out.println("======================================================================");

		// CSV Output for automation
		// Format: SEND_INTERVAL,CLOUD_ONLY,Cloud_Energy,Fog_Energy,Total_Energy,Cloud_Cost,Fog_Cost,Total_Cost,Network_Usage,Movement_Cost,Congestion_Time,Tiered_Storage_Cost,Hot_Data,Cold_Data,Latency_Count,Latency_Mean,Latency_StdDev,Latency_Min,Latency_P50,Latency_P90,Latency_P95,Latency_P99,Latency_Max,Ingestion_Total_Bytes,Ingestion_Total_Tuples,Ingestion_Avg_Rate_Bps,Throughput_Total_Bytes,Throughput_Total_Tuples,Throughput_Avg_Rate_Bps,Throughput_Fog_Tuples,Throughput_Cloud_Tuples
		System.out.println("CSV_RESULT:" + SEND_INTERVAL + "," + CLOUD_ONLY + "," +
				String.format(Locale.US, "%.2f", cloudEnergy) + "," +
				String.format(Locale.US, "%.2f", fogEnergy) + "," +
				String.format(Locale.US, "%.2f", totalEnergy) + "," +
				String.format(Locale.US, "%.2f", cloudProcessingCost) + "," +
				String.format(Locale.US, "%.2f", fogProcessingCost) + "," +
				String.format(Locale.US, "%.2f", totalProcessingCost) + "," +
				String.format(Locale.US, "%.2f", totalNetworkUsage) + "," +
				String.format(Locale.US, "%.2f", totalMovementCost) + "," +
				String.format(Locale.US, "%.2f", totalSystemCongestionTime) + "," +
                String.format(Locale.US, "%.4f", tieredStorageCost) + "," +
                String.format(Locale.US, "%.2f", hotData) + "," +
                String.format(Locale.US, "%.2f", coldData) + "," +
                String.format(Locale.US, "%.0f", primaryLatencyStats.getOrDefault("count", 0.0)) + "," +
                String.format(Locale.US, "%.2f", primaryLatencyStats.getOrDefault("mean", 0.0)) + "," +
                String.format(Locale.US, "%.2f", primaryLatencyStats.getOrDefault("stddev", 0.0)) + "," +
                String.format(Locale.US, "%.2f", primaryLatencyStats.getOrDefault("min", 0.0)) + "," +
                String.format(Locale.US, "%.2f", primaryLatencyStats.getOrDefault("p50", 0.0)) + "," +
                String.format(Locale.US, "%.2f", primaryLatencyStats.getOrDefault("p90", 0.0)) + "," +
                String.format(Locale.US, "%.2f", primaryLatencyStats.getOrDefault("p95", 0.0)) + "," +
                String.format(Locale.US, "%.2f", primaryLatencyStats.getOrDefault("p99", 0.0)) + "," +
                String.format(Locale.US, "%.2f", primaryLatencyStats.getOrDefault("max", 0.0)) + "," +
                String.format(Locale.US, "%.2f", totalBytesIngested) + "," +
                totalTuplesIngested + "," +
                String.format(Locale.US, "%.2f", avgIngestionRateBps) + "," +
                String.format(Locale.US, "%.2f", totalBytesProcessed) + "," +
                totalTuplesProcessed + "," +
                String.format(Locale.US, "%.2f", avgThroughputRateBps) + "," +
                fogTuplesProcessed + "," +
                cloudTuplesProcessed);

		// Restore quiet logging: this method is also invoked mid-simulation (METRICS_PRINT),
		// and Log.enable() above must not leave verbose per-host/per-VM logging on for the rest of the run.
		Log.disable();
	}


}
