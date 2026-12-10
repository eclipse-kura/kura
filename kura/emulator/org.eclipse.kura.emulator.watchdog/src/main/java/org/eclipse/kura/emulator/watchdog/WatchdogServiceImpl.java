/*******************************************************************************
 * Copyright (c) 2011, 2020 Eurotech and/or its affiliates and others
 * 
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 * 
 * SPDX-License-Identifier: EPL-2.0
 * 
 * Contributors:
 *  Eurotech
 *******************************************************************************/
package org.eclipse.kura.emulator.watchdog;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import org.eclipse.kura.configuration.ConfigurableComponent;
import org.eclipse.kura.watchdog.CriticalComponent;
import org.eclipse.kura.watchdog.WatchdogService;
import org.eclipse.kura.watchdog.WatchdogState;
import org.eclipse.kura.watchdog.WatchdogStatus;
import org.osgi.service.component.ComponentContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class WatchdogServiceImpl implements WatchdogService, ConfigurableComponent {

    private static final Logger logger = LoggerFactory.getLogger(WatchdogServiceImpl.class);

    private static List<CriticalServiceImpl> criticalServiceList;

    private Map<String, Object> properties;
    private ScheduledExecutorService executor;
    private ScheduledFuture<?> future;
    private int pingInterval = 10000; // milliseconds
    private boolean configEnabled = false; // initialized in properties, if false -> no watchdog
    private boolean enabled;

    protected void activate(ComponentContext componentContext, Map<String, Object> properties) {
        this.properties = properties;
        if (properties == null) {
            logger.debug("activating WatchdogService with null props");
        } else {
            logger.debug("activating WatchdogService with {}", properties.toString());
        }
        criticalServiceList = new ArrayList<>();
        this.enabled = false;

        // clean up if this is not our first run
        if (this.executor != null) {
            this.executor.shutdown();
            while (!this.executor.isTerminated()) {
                try {
                    Thread.sleep(500);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    logger.debug(e.getMessage(), e);
                }
            }
            this.executor = null;
        }

        this.executor = Executors.newSingleThreadScheduledExecutor();

        this.future = this.executor.scheduleAtFixedRate(() -> {
            Thread.currentThread().setName(getClass().getSimpleName());
            if (WatchdogServiceImpl.this.configEnabled) {
                doWatchdogLoop();
            }
        }, 0, this.pingInterval, TimeUnit.MILLISECONDS);
    }

    protected void deactivate(ComponentContext componentContext) {
        this.executor.shutdown();
        while (!this.executor.isTerminated()) {
            try {
                Thread.sleep(500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                logger.debug(e.getMessage(), e);
            }
        }
        this.executor = null;
        criticalServiceList = null;
    }

    public void updated(Map<String, Object> properties) {
        logger.debug("updated...");
        if (this.executor == null || this.executor.isShutdown()) {
            logger.warn("WatchdogService is not active. Ignoring configuration update");
            return;
        }
        this.properties = properties;
        if (this.properties != null) {

            Object enabledVal = this.properties.get("enabled");
            if (enabledVal != null) {
                this.configEnabled = (Boolean) enabledVal;
            }
            if (!this.configEnabled) {
                return;
            }
            if (this.properties.get("pingInterval") != null) {
                this.pingInterval = (Integer) this.properties.get("pingInterval");
                if (this.future != null) {
                    this.future.cancel(false);
                    while (!this.future.isDone()) {
                        try {
                            Thread.sleep(500);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            logger.debug(e.getMessage(), e);
                        }
                    }
                }
                this.future = this.executor.scheduleAtFixedRate(() -> {
                    Thread.currentThread().setName(getClass().getSimpleName());
                    if (WatchdogServiceImpl.this.configEnabled) {
                        doWatchdogLoop();
                    }
                }, 0, this.pingInterval, TimeUnit.MILLISECONDS);
            }
        }
    }

    @Override
    public void startWatchdog() {
        this.enabled = true;
    }

    @Override
    public void stopWatchdog() {
        this.enabled = false;
    }

    @Override
    public int getHardwareTimeout() {
        return 0;
    }

    @Override
    public void registerCriticalComponent(CriticalComponent criticalComponent) {
        if (criticalComponent == null) {
            throw rejectRegistration("the critical component is null");
        }
        final String name = criticalComponent.getCriticalComponentName();
        if (name == null || name.trim().isEmpty()) {
            throw rejectRegistration(
                    "the critical component " + criticalComponent.getClass().getName() + " has a null or blank name");
        }
        final int timeout = criticalComponent.getCriticalComponentTimeout();
        if (timeout <= 0) {
            throw rejectRegistration("the critical component '"
                    + name
                    + "' has a timeout of "
                    + timeout
                    + " ms, it must be greater than 0");
        }
        final CriticalServiceImpl service = new CriticalServiceImpl(criticalComponent, name, timeout);
        synchronized (criticalServiceList) {
            // avoid to add same component twice (eg in case of a package updating)
            boolean existing = false;
            for (CriticalServiceImpl csi : criticalServiceList) {
                if (name.compareTo(csi.getName()) == 0) {
                    existing = true;
                }
            }
            if (!existing) {
                criticalServiceList.add(service);
            }
        }

        logger.debug(
                "Added {} , with timeout = {}, list contains {} critical services",
                name,
                timeout,
                criticalServiceList.size());
    }

    private static IllegalArgumentException rejectRegistration(final String reason) {
        final String message = "Critical component registration rejected: " + reason;
        logger.error(message);
        return new IllegalArgumentException(message);
    }

    /**
     * @deprecated use {@link WatchdogServiceImpl#registerCriticalComponent(CriticalComponent)}
     */
    @Override
    @Deprecated
    public void registerCriticalService(CriticalComponent criticalComponent) {
        registerCriticalComponent(criticalComponent);
    }

    @Override
    public void unregisterCriticalComponent(CriticalComponent criticalComponent) {
        synchronized (criticalServiceList) {
            for (int i = 0; i < criticalServiceList.size(); i++) {
                if (criticalComponent.getCriticalComponentName().compareTo(criticalServiceList.get(i).getName()) == 0) {
                    criticalServiceList.remove(i);
                    logger.debug("Critical service {} removed, {}", criticalComponent.getCriticalComponentName(),
                            System.currentTimeMillis());
                }
            }
        }
    }

    /**
     * @deprecated use {@link WatchdogServiceImpl#unregisterCriticalComponent(CriticalComponent)}
     */
    @Override
    @Deprecated
    public void unregisterCriticalService(CriticalComponent criticalComponent) {
        unregisterCriticalComponent(criticalComponent);
    }

    @Override
    public List<CriticalComponent> getCriticalComponents() {
        final List<CriticalServiceImpl> services = criticalServiceList;
        if (services == null) {
            return Collections.emptyList();
        }
        final List<CriticalComponent> result = new ArrayList<>();
        synchronized (services) {
            for (CriticalServiceImpl csi : services) {
                if (csi.getCriticalComponent() != null) {
                    result.add(csi.getCriticalComponent());
                }
            }
        }
        return Collections.unmodifiableList(result);
    }

    @Override
    public void checkin(CriticalComponent criticalService) {
        synchronized (criticalServiceList) {
            for (CriticalServiceImpl csi : criticalServiceList) {
                if (criticalService.getCriticalComponentName().compareTo(csi.getName()) == 0) {
                    csi.update();
                }
            }
        }
    }

    @Override
    public WatchdogStatus getWatchdogStatus() {
        if (!this.configEnabled) {
            return WatchdogStatus.builder().withState(WatchdogState.DISABLED).withRefreshIntervalMs(this.pingInterval)
                    .build();
        }

        return WatchdogStatus.builder() //
                .withState(WatchdogState.DEVICE_UNAVAILABLE) //
                .withRefreshIntervalMs(this.pingInterval) //
                .withFailureReason(Optional.of("The emulated watchdog does not supervise a hardware watchdog device")) //
                .build();
    }

    private void doWatchdogLoop() {
        if (!this.enabled) {
            return;
        }

        boolean failure = false;
        // Critical Services
        synchronized (criticalServiceList) {
            if (!criticalServiceList.isEmpty()) {
                for (CriticalServiceImpl csi : criticalServiceList) {
                    if (csi.isTimedOut()) {
                        failure = true;
                        logger.warn("Critical service {} failed -> SYSTEM REBOOT", csi.getName());
                    }
                }
            }
        }
        if (!failure) {
            refreshWatchdog();
        }
    }

    private void refreshWatchdog() {
        File f = new File("/dev/watchdog");
        if (f.exists()) {
            try (FileOutputStream fos = new FileOutputStream(f); PrintWriter pw = new PrintWriter(fos);) {
                pw.write("w");
                pw.flush();
                fos.getFD().sync();
            } catch (IOException e) {
                logger.info(e.getMessage(), e);
            }
        }
    }

    public boolean isConfigEnabled() {
        return this.configEnabled;
    }

    public void setConfigEnabled(boolean configEnabled) {
        this.configEnabled = configEnabled;
    }
}
