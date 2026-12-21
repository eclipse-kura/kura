/*******************************************************************************
 * Copyright (c) 2026 Eurotech and/or its affiliates and others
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
package org.eclipse.kura.nm.configuration.writer;

import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import org.eclipse.kura.KuraException;
import org.eclipse.kura.executor.CommandExecutorService;
import org.eclipse.kura.net.NetInterfaceStatus;
import org.eclipse.kura.net.NetInterfaceType;
import org.eclipse.kura.net.configuration.NetworkConfigurationServiceCommon;
import org.eclipse.kura.nm.NMDbusConnector;
import org.eclipse.kura.nm.NetworkProperties;
import org.freedesktop.dbus.exceptions.DBusException;
import org.freedesktop.dbus.exceptions.DBusExecutionException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Writes the auto NAT rules.
 * <p>
 * For some connections (e.g. cellular), the name of a network interface is
 * known only when its connection is up and it may change when it reconnects.
 * Each call to {@link #apply(NetworkProperties)} writes the rules immediately,
 * leaving out the interfaces without a name. Then, {@link #refresh()} has to be
 * called when the names may have changed: the rules are written again only if
 * they did. As a fallback, the names are also checked periodically while one of
 * them is missing, NetworkManager cannot be queried or the firewall cannot be
 * written. A new configuration replaces the previous one.
 */
public class AutoNatRulesApplier implements AutoCloseable {

    private static final Logger logger = LoggerFactory.getLogger(AutoNatRulesApplier.class);

    private static final long DEFAULT_RETRY_DELAY_MILLIS = 60000;
    private static final long STOP_TIMEOUT_MILLIS = 5000;

    private static final List<NetInterfaceType> SUPPORTED_NAT_INTERFACE_TYPES = Arrays.asList(NetInterfaceType.ETHERNET,
            NetInterfaceType.WIFI, NetInterfaceType.MODEM, NetInterfaceType.VLAN);

    private final CommandExecutorService commandExecutorService;
    private final Supplier<NMDbusConnector> nmDbusConnectorSupplier;
    private final long retryDelayMillis;

    // Must stay single-threaded: networkProperties, appliedNames and pendingRetry
    // are confined to its thread, and a new configuration relies on running after any
    // previous attempt.
    private final ScheduledThreadPoolExecutor worker;

    private NetworkProperties networkProperties;
    private AppliedNames appliedNames;
    private ScheduledFuture<?> pendingRetry;

    /**
     * The WAN and NAT interface names of the last written rules.
     */
    private static final class AppliedNames {

        private final Set<String> wanInterfaceNames;
        private final Set<String> natInterfaceNames;

        AppliedNames(Set<String> wanInterfaceNames, Set<String> natInterfaceNames) {
            this.wanInterfaceNames = new HashSet<>(wanInterfaceNames);
            this.natInterfaceNames = new HashSet<>(natInterfaceNames);
        }

        boolean containsAll(AppliedNames other) {
            return this.wanInterfaceNames.containsAll(other.wanInterfaceNames)
                    && this.natInterfaceNames.containsAll(other.natInterfaceNames);
        }

        @Override
        public int hashCode() {
            return Objects.hash(this.wanInterfaceNames, this.natInterfaceNames);
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof AppliedNames)) {
                return false;
            }
            AppliedNames other = (AppliedNames) obj;
            return this.wanInterfaceNames.equals(other.wanInterfaceNames)
                    && this.natInterfaceNames.equals(other.natInterfaceNames);
        }
    }

    public AutoNatRulesApplier(CommandExecutorService commandExecutorService,
            Supplier<NMDbusConnector> nmDbusConnectorSupplier) {
        this(commandExecutorService, nmDbusConnectorSupplier, DEFAULT_RETRY_DELAY_MILLIS);
    }

    AutoNatRulesApplier(CommandExecutorService commandExecutorService,
            Supplier<NMDbusConnector> nmDbusConnectorSupplier, long retryDelayMillis) {
        this.commandExecutorService = Objects.requireNonNull(commandExecutorService);
        this.nmDbusConnectorSupplier = Objects.requireNonNull(nmDbusConnectorSupplier);
        this.retryDelayMillis = retryDelayMillis;

        this.worker = new ScheduledThreadPoolExecutor(1);
        // A retry still waiting when the applier is closed must be dropped.
        this.worker.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
        this.worker.setRemoveOnCancelPolicy(true);
    }

    /**
     * Writes the auto NAT rules for the given configuration, replacing any
     * previous one. The rules are written in background: interfaces whose name is
     * not known yet are left out and added when their name is available.
     *
     * @param networkProperties the network configuration
     */
    public void apply(NetworkProperties networkProperties) {
        Objects.requireNonNull(networkProperties);
        final NetworkProperties newProperties = new NetworkProperties(new HashMap<>(networkProperties.getProperties()));
        try {
            this.worker.execute(() -> {
                this.networkProperties = newProperties;
                this.appliedNames = null;
                applyRulesAndRetryIfNeeded();
            });
        } catch (RejectedExecutionException e) {
            logger.warn("Auto NAT rules applier closed. Auto NAT rules not applied.");
        }
    }

    /**
     * Checks in background the interface names of the current configuration, and
     * writes the auto NAT rules again if they changed. It does nothing if no
     * configuration has been applied yet.
     */
    public void refresh() {
        try {
            this.worker.execute(() -> {
                if (Objects.nonNull(this.networkProperties)) {
                    applyRulesAndRetryIfNeeded();
                }
            });
        } catch (RejectedExecutionException e) {
            logger.debug("Auto NAT rules applier closed. Refresh discarded.");
        }
    }

    /**
     * Drops any pending retry and releases the worker thread. A write in progress
     * is completed, waiting for it at most {@value #STOP_TIMEOUT_MILLIS}
     * milliseconds.
     */
    @Override
    public void close() {
        this.worker.shutdown();
        try {
            if (!this.worker.awaitTermination(STOP_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)) {
                logger.warn("Auto NAT rules applier did not stop within {} milliseconds", STOP_TIMEOUT_MILLIS);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void applyRulesAndRetryIfNeeded() {
        cancelPendingRetry();
        if (applyRules()) {
            return;
        }

        logger.debug("Auto NAT rules not complete yet. Retrying in {} ms.", this.retryDelayMillis);
        try {
            this.pendingRetry = this.worker.schedule(this::applyRulesAndRetryIfNeeded, this.retryDelayMillis,
                    TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException e) {
            logger.debug("Auto NAT rules applier closed. Retry discarded.");
        }
    }

    private void cancelPendingRetry() {
        if (this.pendingRetry != null) {
            this.pendingRetry.cancel(false);
            this.pendingRetry = null;
        }
    }

    /**
     * Makes one attempt to write the auto NAT rules of the current configuration,
     * if the interface names changed since the last write.
     *
     * @return true if nothing else has to be done, false if the attempt has to be
     *         repeated
     */
    private boolean applyRules() {
        final NMDbusConnector connector = this.nmDbusConnectorSupplier.get();
        if (Objects.isNull(connector)) {
            logger.warn("NMDbusConnector not available. Keeping the current auto NAT rules.");
            return false;
        }

        try {
            return writeFirewallNatRules(connector);
        } catch (DBusException | DBusExecutionException | IllegalStateException e) {
            // IllegalStateException is thrown when ModemManager does not expose a modem
            logger.warn("Cannot retrieve the interface names from NetworkManager. Keeping the current auto NAT rules.",
                    e);
            return false;
        } catch (RuntimeException e) {
            logger.error("Failed to write the auto NAT rules.", e);
            return true;
        }
    }

    private boolean writeFirewallNatRules(NMDbusConnector connector) throws DBusException {
        Set<String> interfaceIds = NetworkConfigurationServiceCommon
                .getNetworkInterfaceNamesInConfig(this.networkProperties.getProperties());
        Set<String> wanInterfaceNames = new HashSet<>();
        Set<String> natInterfaceNames = new HashSet<>();
        boolean allNamesResolved = true;

        for (String interfaceId : interfaceIds) {
            if (isWanInterface(interfaceId)) {
                allNamesResolved &= addInterfaceName(connector, interfaceId, wanInterfaceNames);
            } else if (isNatValid(interfaceId)) {
                allNamesResolved &= addInterfaceName(connector, interfaceId, natInterfaceNames);
            }
        }

        AppliedNames currentNames = new AppliedNames(wanInterfaceNames, natInterfaceNames);
        if (currentNames.equals(this.appliedNames)) {
            return allNamesResolved;
        }
        if (!allNamesResolved && this.appliedNames != null && this.appliedNames.containsAll(currentNames)) {
            logger.debug("Some interface names are not available. Keeping the current auto NAT rules.");
            return false;
        }

        try {
            FirewallNatConfigWriter firewallNatConfigWriter = new FirewallNatConfigWriter(this.commandExecutorService,
                    new LinkedList<>(wanInterfaceNames), new LinkedList<>(natInterfaceNames));
            firewallNatConfigWriter.writeConfiguration();
            this.appliedNames = currentNames;
            return allNamesResolved;
        } catch (KuraException e) {
            logger.error("Failed to write NAT configuration.", e);
            this.appliedNames = null;
            return false;
        }
    }

    private boolean addInterfaceName(NMDbusConnector connector, String interfaceId, Set<String> interfaceNames)
            throws DBusException {
        Optional<String> interfaceName = getInterfaceName(connector, interfaceId);
        if (!interfaceName.isPresent()) {
            logger.debug("Interface name for {} not available yet. Leaving it out of the auto NAT rules.", interfaceId);
            return false;
        }
        interfaceNames.add(interfaceName.get());
        return true;
    }

    private Optional<String> getInterfaceName(NMDbusConnector connector, String interfaceId) throws DBusException {
        String interfaceName = connector.getInterfaceName(interfaceId);
        if (Objects.nonNull(interfaceName) && !interfaceName.isEmpty()) {
            return Optional.of(interfaceName);
        }

        // NetworkManager returns an empty name for some interfaces whose connection
        // is not up yet.
        Optional<NetInterfaceType> type = NetworkConfigurationServiceCommon.getNetworkTypeFromProperties(interfaceId,
                this.networkProperties.getProperties());
        if (type.isPresent() && NetInterfaceType.MODEM.equals(type.get())) {
            return Optional.empty();
        }
        return Optional.of(interfaceId);
    }

    private boolean isWanInterface(String interfaceName) {
        Optional<NetInterfaceStatus> status = getNetInterfaceStatus(interfaceName);

        if (status.isPresent()) {
            return status.get() == NetInterfaceStatus.netIPv4StatusEnabledWAN;
        }
        return false;
    }

    private boolean isNatValid(String interfaceName) {
        Optional<NetInterfaceType> type = NetworkConfigurationServiceCommon.getNetworkTypeFromProperties(interfaceName,
                this.networkProperties.getProperties());
        Optional<Boolean> isNatEnabled = this.networkProperties.getOpt(Boolean.class,
                "net.interface.%s.config.nat.enabled", interfaceName);
        Optional<NetInterfaceStatus> status = getNetInterfaceStatus(interfaceName);

        if (type.isPresent() && isNatEnabled.isPresent() && status.isPresent()) {
            boolean isSupportedType = SUPPORTED_NAT_INTERFACE_TYPES.contains(type.get());
            boolean isNat = isNatEnabled.get();
            boolean isLan = status.get() == NetInterfaceStatus.netIPv4StatusEnabledLAN;

            return isSupportedType && isNat && isLan;
        }

        return false;
    }

    private Optional<NetInterfaceStatus> getNetInterfaceStatus(String interfaceName) {
        Optional<String> interfaceStatus = this.networkProperties.getOpt(String.class,
                "net.interface.%s.config.ip4.status", interfaceName);
        if (interfaceStatus.isPresent()) {
            return Optional.of(NetInterfaceStatus.valueOf(interfaceStatus.get()));
        } else {
            return Optional.empty();
        }
    }
}
