package net.coreprotect.listener.entity;

import java.util.List;
import net.coreprotect.utility.EntitySpawnTracking;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Vehicle;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.vehicle.VehicleMoveEvent;

public final class VehicleMoveListener implements Listener {
    @EventHandler(priority = EventPriority.MONITOR)
    public void onVehicleMove(VehicleMoveEvent event) {
        Vehicle vehicle = event.getVehicle();
        if (vehicle != null) {
            boolean vehicleTracked = EntitySpawnTracking.isTrackedCachedOrMarked(vehicle);
            List<Entity> passengers = vehicle.getPassengers();
            boolean passengerTracked = false;
            if (passengers != null && !passengers.isEmpty()) {
                for (Entity passenger : passengers) {
                    if (EntitySpawnTracking.isTrackedCachedOrMarked(passenger)) {
                        passengerTracked = true;
                        break;
                    }
                }
            }

            if (vehicleTracked || passengerTracked) {
                Location from = event.getFrom();
                Location to = event.getTo();
                if (EntitySpawnTracking.changesSection(from, to)) {
                    if (vehicleTracked) {
                        EntitySpawnTracking.handleSectionChange(vehicle, to);
                    }

                    if (passengerTracked) {
                        for (Entity passenger : passengers) {
                            if (EntitySpawnTracking.isTrackedCachedOrMarked(passenger)) {
                                EntitySpawnTracking.handleSectionChange(passenger, to);
                            }
                        }
                    }
                }
            }
        }
    }
}
