package org.fog.placement;

import java.util.List;
import java.util.Map;

import org.cloudbus.cloudsim.Host;
import org.cloudbus.cloudsim.Vm;
import org.cloudbus.cloudsim.core.GuestEntity;
import org.cloudbus.cloudsim.core.HostEntity;
import org.cloudbus.cloudsim.power.PowerHost;
import org.cloudbus.cloudsim.power.PowerVmAllocationPolicyMigrationAbstract;
import org.cloudbus.cloudsim.selectionPolicies.SelectionPolicy;
import org.fog.entities.FogDevice;

public class FogDeviceVmAllocationPolicy extends PowerVmAllocationPolicyMigrationAbstract {

    private FogDevice cloud;

    public FogDeviceVmAllocationPolicy(List<? extends Host> list, SelectionPolicy<GuestEntity> vmSelectionPolicy, FogDevice cloud) {
        super(list, vmSelectionPolicy);
        this.cloud = cloud;
    }

    @Override
    public boolean allocateHostForVm(Vm vm) {
        if (super.allocateHostForVm(vm)) {
            return true;
        }

        // If allocation fails, try to allocate on the cloud
        System.out.println("VmAllocationPolicy: No suitable host found for VM #" + vm.getId() + ". Trying to place on cloud.");
        if (cloud.getVmAllocationPolicy().allocateHostForVm(vm)) {
            System.out.println("VmAllocationPolicy: VM #" + vm.getId() + " placed on cloud.");
            return true;
        }

        System.out.println("VmAllocationPolicy: CRITICAL - Could not allocate VM #" + vm.getId() + " on cloud either.");
        return false;
    }

    @Override
    public PowerHost findHostForGuest(GuestEntity vm) {
        for (HostEntity hostEntity : getHostList()) {
            PowerHost host = (PowerHost) hostEntity;
            if (host.isSuitableForGuest(vm)) {
                if (host.getUtilizationOfCpuMips() < host.getTotalMips()) {
                    return host;
                }
            }
        }
        return null;
    }

    public PowerHost findHostForGuest(GuestEntity vm, HostEntity hostToAvoid) {
        for (HostEntity hostEntity : getHostList()) {
            PowerHost host = (PowerHost) hostEntity;
            if (host.getId() == hostToAvoid.getId()) {
                continue;
            }
            if (host.isSuitableForGuest(vm)) {
                if (host.getUtilizationOfCpuMips() < host.getTotalMips()) {
                    return host;
                }
            }
        }
        return null;
    }
    
    @Override
    protected boolean isHostOverUtilized(PowerHost host) {
        return false; // We don't want to trigger migrations due to over-utilization in this policy
    }

    @Override
    public void deallocateHostForVm(Vm vm) {
        Host host = (Host) vm.getHost();
        if (host != null) {
            super.deallocateHostForVm(vm);
        }
    }

    @Override
    public Host getHost(Vm vm) {
        return (Host) vm.getHost();
    }

    @Override
    public Host getHost(int vmId, int userId) {
        for (HostEntity hostEntity : getHostList()) {
            Host host = (Host) hostEntity;
            Vm vm = host.getVm(vmId, userId);
            if (vm != null) {
                return host;
            }
        }
        return null;
    }
}
