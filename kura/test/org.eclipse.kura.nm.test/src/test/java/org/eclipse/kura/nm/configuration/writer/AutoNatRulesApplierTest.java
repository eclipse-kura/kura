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
 ******************************************************************************/
package org.eclipse.kura.nm.configuration.writer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import org.eclipse.kura.KuraErrorCode;
import org.eclipse.kura.KuraException;
import org.eclipse.kura.core.testutil.TestUtil;
import org.eclipse.kura.executor.CommandExecutorService;
import org.eclipse.kura.linux.net.iptables.LinuxFirewall;
import org.eclipse.kura.linux.net.iptables.NATRule;
import org.eclipse.kura.nm.NMDbusConnector;
import org.eclipse.kura.nm.NetworkProperties;
import org.freedesktop.dbus.exceptions.DBusException;
import org.freedesktop.dbus.exceptions.DBusExecutionException;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;

public class AutoNatRulesApplierTest {

    private static final String WAN_STATUS = "netIPv4StatusEnabledWAN";
    private static final String LAN_STATUS = "netIPv4StatusEnabledLAN";
    private static final String DISABLED_STATUS = "netIPv4StatusDisabled";
    private static final long SHORT_RETRY_DELAY_MILLIS = 50;
    private static final long NO_MORE_CALLS_WAIT_MILLIS = 300;

    private final Map<String, Object> properties = new HashMap<>();
    private final List<String> interfaceIds = new LinkedList<>();

    private LinuxFirewall originalLinuxFirewall;
    private LinuxFirewall linuxFirewallMock;
    private NMDbusConnector nmDbusConnectorMock;
    private boolean isNmDbusConnectorAvailable = true;
    private AutoNatRulesApplier applier;
    private NetworkProperties networkProperties;
    private Exception occurredException;
    private Boolean isAttemptComplete;
    private boolean wasInterruptFlagRestored;
    private final CountDownLatch firewallWriteStarted = new CountDownLatch(1);
    private final CountDownLatch firewallWriteReleased = new CountDownLatch(1);

    @Before
    public void setUp() throws Exception {
        this.originalLinuxFirewall =
                (LinuxFirewall) getLinuxFirewallInstanceField().get(null);
        this.linuxFirewallMock = mock(LinuxFirewall.class);
        getLinuxFirewallInstanceField().set(null, this.linuxFirewallMock);

        this.nmDbusConnectorMock = mock(NMDbusConnector.class);
    }

    @After
    public void tearDown() throws Exception {
        this.firewallWriteReleased.countDown();
        if (this.applier != null) {
            this.applier.close();
        }
        getLinuxFirewallInstanceField().set(null, this.originalLinuxFirewall);
    }

    /*
     * Scenarios
     */

    @Test
    public void shouldWriteNatRuleFromLanToWanInterface() throws Throwable {
        givenEthernetInterface("eth0", WAN_STATUS, false);
        givenEthernetInterface("eth1", LAN_STATUS, true);
        givenNetworkManagerInterfaceName("eth0", "eth0");
        givenNetworkManagerInterfaceName("eth1", "eth1");
        givenAutoNatRulesApplier();

        whenRulesAreApplied();

        thenNatRulesWritten(1);
        thenLastWrittenNatRulesAre("eth1->eth0");
        thenNoRetryIsNeeded();
    }

    @Test
    public void shouldNotWriteNatRuleWhenNatIsDisabledOnLanInterface() throws Throwable {
        givenEthernetInterface("eth0", WAN_STATUS, false);
        givenEthernetInterface("eth1", LAN_STATUS, false);
        givenNetworkManagerInterfaceName("eth0", "eth0");
        givenNetworkManagerInterfaceName("eth1", "eth1");
        givenAutoNatRulesApplier();

        whenRulesAreApplied();

        thenNatRulesWritten(1);
        thenLastWrittenNatRulesAre();
    }

    @Test
    public void shouldUseInterfaceIdWhenNameOfNonModemInterfaceIsNotAvailable() throws Throwable {
        givenEthernetInterface("eth0", WAN_STATUS, false);
        givenEthernetInterface("eth1", LAN_STATUS, true);
        givenNetworkManagerInterfaceName("eth0", "");
        givenNetworkManagerInterfaceName("eth1", "");
        givenAutoNatRulesApplier();

        whenRulesAreApplied();

        thenNatRulesWritten(1);
        thenLastWrittenNatRulesAre("eth1->eth0");
    }

    @Test
    public void shouldSkipModemWhenItsInterfaceNameIsNotAvailable() throws Throwable {
        givenModemInterface("1-1.2", WAN_STATUS);
        givenEthernetInterface("eth1", LAN_STATUS, true);
        givenNetworkManagerInterfaceName("1-1.2", "");
        givenNetworkManagerInterfaceName("eth1", "eth1");
        givenAutoNatRulesApplier();

        whenRulesAreApplied();

        thenNatRulesWritten(1);
        thenLastWrittenNatRulesAre();
        thenRetryIsNeeded();
    }

    @Test
    public void shouldWriteNatRuleWhenModemInterfaceNameBecomesAvailable() throws Throwable {
        givenModemInterface("1-1.2", WAN_STATUS);
        givenEthernetInterface("eth1", LAN_STATUS, true);
        givenNetworkManagerInterfaceName("1-1.2", "", "wwan0");
        givenNetworkManagerInterfaceName("eth1", "eth1");
        givenAutoNatRulesApplier();

        whenRulesAreApplied();
        whenRulesAreApplied();

        thenNatRulesWritten(2);
        thenLastWrittenNatRulesAre("eth1->wwan0");
        thenNoRetryIsNeeded();
    }

    @Test
    public void shouldRewriteNatRuleWhenModemInterfaceNameChanges() throws Throwable {
        givenModemInterface("1-1.2", WAN_STATUS);
        givenEthernetInterface("eth1", LAN_STATUS, true);
        givenNetworkManagerInterfaceName("1-1.2", "wwan0", "wwan1");
        givenNetworkManagerInterfaceName("eth1", "eth1");
        givenAutoNatRulesApplier();

        whenRulesAreApplied();
        whenRulesAreApplied();

        thenNatRulesWritten(2);
        thenLastWrittenNatRulesAre("eth1->wwan1");
    }

    @Test
    public void shouldNotRewriteNatRulesWhileModemNameIsMissing() throws Throwable {
        givenModemInterface("1-1.2", WAN_STATUS);
        givenEthernetInterface("eth1", LAN_STATUS, true);
        givenNetworkManagerInterfaceName("1-1.2", "");
        givenNetworkManagerInterfaceName("eth1", "eth1");
        givenAutoNatRulesApplier();

        whenRulesAreApplied();
        whenRulesAreApplied();
        whenRulesAreApplied();

        thenNatRulesWritten(1);
        thenRetryIsNeeded();
    }

    @Test
    public void shouldNotWaitForModemThatIsNeitherWanNorLan() throws Throwable {
        givenEthernetInterface("eth0", WAN_STATUS, false);
        givenEthernetInterface("eth1", LAN_STATUS, true);
        givenModemInterface("1-1.2", DISABLED_STATUS);
        givenNetworkManagerInterfaceName("eth0", "eth0");
        givenNetworkManagerInterfaceName("eth1", "eth1");
        givenNetworkManagerInterfaceName("1-1.2", "");
        givenAutoNatRulesApplier();

        whenRulesAreApplied();

        thenLastWrittenNatRulesAre("eth1->eth0");
        thenNoRetryIsNeeded();
        thenInterfaceNameNeverRequested("1-1.2");
    }

    @Test
    public void shouldWriteNatRulesAgainForANewConfiguration() throws Throwable {
        givenEthernetInterface("eth0", WAN_STATUS, false);
        givenEthernetInterface("eth1", LAN_STATUS, true);
        givenNetworkManagerInterfaceName("eth0", "eth0");
        givenNetworkManagerInterfaceName("eth1", "eth1");
        givenAutoNatRulesApplier();

        whenRulesAreApplied();
        whenRulesAreAppliedForANewConfiguration();

        thenNatRulesWritten(2);
        thenLastWrittenNatRulesAre("eth1->eth0");
    }

    @Test
    public void shouldNeedRetryWhenFirewallFails() throws Throwable {
        givenEthernetInterface("eth0", WAN_STATUS, false);
        givenEthernetInterface("eth1", LAN_STATUS, true);
        givenNetworkManagerInterfaceName("eth0", "eth0");
        givenNetworkManagerInterfaceName("eth1", "eth1");
        givenFirewallFailingOnFirstWrite();
        givenAutoNatRulesApplier();

        whenRulesAreApplied();

        thenNatRulesWritten(1);
        thenRetryIsNeeded();
    }

    @Test
    public void shouldRetryWritingNatRulesWhenFirewallFails() throws Throwable {
        givenEthernetInterface("eth0", WAN_STATUS, false);
        givenEthernetInterface("eth1", LAN_STATUS, true);
        givenNetworkManagerInterfaceName("eth0", "eth0");
        givenNetworkManagerInterfaceName("eth1", "eth1");
        givenFirewallFailingOnFirstWrite();
        givenAutoNatRulesApplier();

        whenRulesAreApplied();
        whenRulesAreApplied();

        thenNatRulesWritten(2);
        thenLastWrittenNatRulesAre("eth1->eth0");
        thenNoRetryIsNeeded();
    }

    @Test
    public void shouldKeepNatRulesWhenNetworkManagerIsNotAvailable() throws Throwable {
        givenEthernetInterface("eth0", WAN_STATUS, false);
        givenEthernetInterface("eth1", LAN_STATUS, true);
        givenNetworkManagerNotAvailable();
        givenAutoNatRulesApplier();

        whenRulesAreApplied();

        thenNatRulesNeverWritten();
        thenRetryIsNeeded();
    }

    @Test
    public void shouldKeepNatRulesWhenNetworkManagerQueryFails() throws Throwable {
        givenEthernetInterface("eth0", WAN_STATUS, false);
        givenEthernetInterface("eth1", LAN_STATUS, true);
        givenNetworkManagerQueryFailing();
        givenAutoNatRulesApplier();

        whenRulesAreApplied();

        thenNatRulesNeverWritten();
        thenRetryIsNeeded();
    }

    @Test
    public void shouldRejectMissingNetworkProperties() throws Throwable {
        givenAutoNatRulesApplier();

        whenMissingConfigurationIsApplied();

        thenNullPointerExceptionOccurred();
        thenNatRulesNeverWritten();
    }

    @Test
    public void shouldWriteNatRulesWhenConfigurationIsApplied() throws Throwable {
        givenEthernetInterface("eth0", WAN_STATUS, false);
        givenEthernetInterface("eth1", LAN_STATUS, true);
        givenNetworkManagerInterfaceName("eth0", "eth0");
        givenNetworkManagerInterfaceName("eth1", "eth1");
        givenAutoNatRulesApplier();

        whenConfigurationIsApplied();

        thenNatRulesEventuallyWritten();
        thenLastWrittenNatRulesAre("eth1->eth0");
    }

    @Test
    public void shouldNotRetryWhenAllNamesAreResolved() throws Throwable {
        givenEthernetInterface("eth0", WAN_STATUS, false);
        givenEthernetInterface("eth1", LAN_STATUS, true);
        givenNetworkManagerInterfaceName("eth0", "eth0");
        givenNetworkManagerInterfaceName("eth1", "eth1");
        givenAutoNatRulesApplierWithShortRetryDelay();

        whenConfigurationIsApplied();

        thenNatRulesEventuallyWritten(1);
        thenInterfaceNameRequestedOnlyOnce("eth0");
    }

    @Test
    public void shouldRetryUntilModemNameIsAvailable() throws Throwable {
        givenModemInterface("1-1.2", WAN_STATUS);
        givenEthernetInterface("eth1", LAN_STATUS, true);
        givenNetworkManagerInterfaceName("1-1.2", "", "", "wwan0");
        givenNetworkManagerInterfaceName("eth1", "eth1");
        givenAutoNatRulesApplierWithShortRetryDelay();

        whenConfigurationIsApplied();

        thenNatRulesEventuallyWritten(2);
        thenLastWrittenNatRulesAre("eth1->wwan0");
        thenInterfaceNameNoLongerRequested("1-1.2", 3);
    }

    @Test
    public void shouldStopRetryingWhenApplierIsClosed() throws Throwable {
        givenModemInterface("1-1.2", WAN_STATUS);
        givenEthernetInterface("eth1", LAN_STATUS, true);
        givenNetworkManagerInterfaceName("1-1.2", "");
        givenNetworkManagerInterfaceName("eth1", "eth1");
        givenAutoNatRulesApplierWithShortRetryDelay();
        givenConfigurationAppliedAndRetrying("1-1.2");

        whenApplierIsClosed();

        thenNoExceptionOccurred();
        thenInterfaceNameNoLongerRequested("1-1.2");
    }

    @Test
    public void shouldDropRetriesOfPreviousConfiguration() throws Throwable {
        givenModemInterface("1-1.2", WAN_STATUS);
        givenEthernetInterface("eth1", LAN_STATUS, true);
        givenNetworkManagerInterfaceName("1-1.2", "");
        givenNetworkManagerInterfaceName("eth1", "eth1");
        givenAutoNatRulesApplierWithShortRetryDelay();
        givenConfigurationAppliedAndRetrying("1-1.2");

        whenConfigurationWithDisabledModemIsApplied("1-1.2");

        thenNatRulesEventuallyWritten(2);
        thenInterfaceNameNoLongerRequested("1-1.2");
    }

    @Test
    public void shouldShutDownWorkerWhenApplierIsClosed() throws Throwable {
        givenAutoNatRulesApplier();

        whenConfigurationIsApplied();
        whenApplierIsClosed();

        thenWorkerIsTerminated();
    }

    @Test
    public void shouldNotWriteNatRulesWhenConfigurationIsAppliedAfterClose() throws Throwable {
        givenEthernetInterface("eth0", WAN_STATUS, false);
        givenEthernetInterface("eth1", LAN_STATUS, true);
        givenNetworkManagerInterfaceName("eth0", "eth0");
        givenNetworkManagerInterfaceName("eth1", "eth1");
        givenAutoNatRulesApplier();
        givenApplierClosed();

        whenConfigurationIsApplied();

        thenNoExceptionOccurred();
        thenNatRulesNeverWritten();
    }

    @Test
    public void shouldWriteNatRuleWhenNameOfLanModemBecomesAvailable() throws Throwable {
        givenEthernetInterface("eth0", WAN_STATUS, false);
        givenModemInterface("1-1.2", LAN_STATUS);
        givenNatEnabled("1-1.2");
        givenNetworkManagerInterfaceName("eth0", "eth0");
        givenNetworkManagerInterfaceName("1-1.2", "", "wwan0");
        givenAutoNatRulesApplier();

        whenRulesAreApplied();
        whenRulesAreApplied();

        thenNatRulesWritten(2);
        thenLastWrittenNatRulesAre("wwan0->eth0");
    }

    @Test
    public void shouldUseInterfaceIdWhenInterfaceWithoutTypeHasNoName() throws Throwable {
        givenInterfaceWithoutType("eth0", WAN_STATUS);
        givenEthernetInterface("eth1", LAN_STATUS, true);
        givenNetworkManagerInterfaceName("eth0", "");
        givenNetworkManagerInterfaceName("eth1", "eth1");
        givenAutoNatRulesApplier();

        whenRulesAreApplied();

        thenNatRulesWritten(1);
        thenLastWrittenNatRulesAre("eth1->eth0");
    }

    @Test
    public void shouldNotWriteNatRuleFromInterfaceWithoutType() throws Throwable {
        givenEthernetInterface("eth0", WAN_STATUS, false);
        givenInterfaceWithoutType("eth1", LAN_STATUS);
        givenNatEnabled("eth1");
        givenNetworkManagerInterfaceName("eth0", "eth0");
        givenNetworkManagerInterfaceName("eth1", "eth1");
        givenAutoNatRulesApplier();

        whenRulesAreApplied();

        thenNatRulesWritten(1);
        thenLastWrittenNatRulesAre();
    }

    @Test
    public void shouldNotWriteNatRuleWhenNatEnabledPropertyIsMissing() throws Throwable {
        givenEthernetInterface("eth0", WAN_STATUS, false);
        givenInterface("eth1", "ETHERNET", LAN_STATUS);
        givenNetworkManagerInterfaceName("eth0", "eth0");
        givenNetworkManagerInterfaceName("eth1", "eth1");
        givenAutoNatRulesApplier();

        whenRulesAreApplied();

        thenNatRulesWritten(1);
        thenLastWrittenNatRulesAre();
    }

    @Test
    public void shouldNotWriteNatRuleFromWanInterfaceWithNatEnabled() throws Throwable {
        givenEthernetInterface("eth0", WAN_STATUS, true);
        givenEthernetInterface("eth1", WAN_STATUS, false);
        givenNetworkManagerInterfaceName("eth0", "eth0");
        givenNetworkManagerInterfaceName("eth1", "eth1");
        givenAutoNatRulesApplier();

        whenRulesAreApplied();

        thenNatRulesWritten(1);
        thenLastWrittenNatRulesAre();
    }

    @Test
    public void shouldNotWriteNatRuleFromUnsupportedInterfaceType() throws Throwable {
        givenEthernetInterface("eth0", WAN_STATUS, false);
        givenInterface("lo", "LOOPBACK", LAN_STATUS);
        givenNatEnabled("lo");
        givenNetworkManagerInterfaceName("eth0", "eth0");
        givenNetworkManagerInterfaceName("lo", "lo");
        givenAutoNatRulesApplier();

        whenRulesAreApplied();

        thenNatRulesWritten(1);
        thenLastWrittenNatRulesAre();
    }

    @Test
    public void shouldKeepNatRulesWhenNetworkManagerCallFails() throws Throwable {
        givenEthernetInterface("eth0", WAN_STATUS, false);
        givenEthernetInterface("eth1", LAN_STATUS, true);
        givenNetworkManagerCallFailing();
        givenAutoNatRulesApplier();

        whenRulesAreApplied();

        thenNatRulesNeverWritten();
        thenRetryIsNeeded();
    }

    @Test
    public void shouldRetryWhenModemIsNotExposedByModemManager() throws Throwable {
        givenEthernetInterface("eth0", WAN_STATUS, false);
        givenEthernetInterface("eth1", LAN_STATUS, true);
        givenNetworkManagerInterfaceName("eth1", "eth1");
        givenModemNotExposedByModemManagerOnFirstQuery("eth0");
        givenAutoNatRulesApplierWithShortRetryDelay();

        whenConfigurationIsApplied();

        thenNatRulesEventuallyWritten();
        thenLastWrittenNatRulesAre("eth1->eth0");
    }

    @Test
    public void shouldNotFailWhenInterfaceStatusIsInvalid() throws Throwable {
        givenEthernetInterface("eth0", "notAValidStatus", false);
        givenNetworkManagerInterfaceName("eth0", "eth0");
        givenAutoNatRulesApplier();

        whenRulesAreApplied();

        thenNoExceptionOccurred();
        thenNatRulesNeverWritten();
        thenNoRetryIsNeeded();
    }

    @Test
    public void shouldNotFailWhenApplierIsClosedBeforeApplyingAnyConfiguration() throws Throwable {
        givenAutoNatRulesApplier();

        whenApplierIsClosed();

        thenNoExceptionOccurred();
        thenWorkerIsTerminated();
    }

    @Test
    public void shouldRestoreInterruptFlagWhenCloseIsInterrupted() throws Throwable {
        givenEthernetInterface("eth0", WAN_STATUS, false);
        givenEthernetInterface("eth1", LAN_STATUS, true);
        givenNetworkManagerInterfaceName("eth0", "eth0");
        givenNetworkManagerInterfaceName("eth1", "eth1");
        givenFirewallBlockingOnWrite();
        givenAutoNatRulesApplier();
        givenConfigurationAppliedAndWritingNatRules();

        whenApplierIsClosedFromInterruptedThread();

        thenInterruptFlagIsRestored();
    }

    @Test
    public void shouldWriteNatRuleWhenModemNameIsAvailableAfterRefresh() throws Throwable {
        givenModemInterface("1-1.2", WAN_STATUS);
        givenEthernetInterface("eth1", LAN_STATUS, true);
        givenNetworkManagerInterfaceName("1-1.2", "", "wwan0");
        givenNetworkManagerInterfaceName("eth1", "eth1");
        givenAutoNatRulesApplier();
        givenConfigurationAppliedAndNatRulesWritten();

        whenRulesAreRefreshed();

        thenNatRulesEventuallyWritten(2);
        thenLastWrittenNatRulesAre("eth1->wwan0");
    }

    @Test
    public void shouldRewriteNatRuleWhenModemNameChangesAfterAllNamesWereResolved() throws Throwable {
        givenModemInterface("1-1.2", WAN_STATUS);
        givenEthernetInterface("eth1", LAN_STATUS, true);
        givenNetworkManagerInterfaceName("1-1.2", "ppp0", "ppp1");
        givenNetworkManagerInterfaceName("eth1", "eth1");
        givenAutoNatRulesApplier();
        givenConfigurationAppliedAndNatRulesWritten();

        whenRulesAreRefreshed();

        thenNatRulesEventuallyWritten(2);
        thenLastWrittenNatRulesAre("eth1->ppp1");
    }

    @Test
    public void shouldNotRewriteNatRulesWhenNamesDidNotChangeAfterRefresh() throws Throwable {
        givenEthernetInterface("eth0", WAN_STATUS, false);
        givenEthernetInterface("eth1", LAN_STATUS, true);
        givenNetworkManagerInterfaceName("eth0", "eth0");
        givenNetworkManagerInterfaceName("eth1", "eth1");
        givenAutoNatRulesApplier();
        givenConfigurationAppliedAndNatRulesWritten();

        whenRulesAreRefreshed();

        thenInterfaceNameNoLongerRequested("eth0", 2);
        thenNatRulesWritten(1);
    }

    @Test
    public void shouldKeepNatRulesWhileModemIsReconnecting() throws Throwable {
        givenModemInterface("1-1.2", WAN_STATUS);
        givenEthernetInterface("eth1", LAN_STATUS, true);
        givenNetworkManagerInterfaceName("1-1.2", "ppp0", "");
        givenNetworkManagerInterfaceName("eth1", "eth1");
        givenAutoNatRulesApplier();

        whenRulesAreApplied();
        whenRulesAreApplied();

        thenNatRulesWritten(1);
        thenLastWrittenNatRulesAre("eth1->ppp0");
        thenRetryIsNeeded();
    }

    @Test
    public void shouldRemoveNatRulesDisabledByANewConfigurationWhileModemNameIsMissing() throws Throwable {
        givenModemInterface("1-1.2", WAN_STATUS);
        givenEthernetInterface("eth1", LAN_STATUS, true);
        givenNetworkManagerInterfaceName("1-1.2", "ppp0", "");
        givenNetworkManagerInterfaceName("eth1", "eth1");
        givenAutoNatRulesApplier();

        whenRulesAreApplied();
        whenRulesAreAppliedForANewConfiguration();

        thenNatRulesWritten(2);
        thenLastWrittenNatRulesAre();
    }

    @Test
    public void shouldWriteNatRulesAgainAfterAFailedWriteOfANewConfiguration() throws Throwable {
        givenEthernetInterface("eth0", WAN_STATUS, false);
        givenEthernetInterface("eth1", LAN_STATUS, true);
        givenNetworkManagerInterfaceName("eth0", "eth0");
        givenNetworkManagerInterfaceName("eth1", "eth1");
        givenFirewallFailingOnSecondWrite();
        givenAutoNatRulesApplier();

        whenRulesAreApplied();
        whenRulesAreAppliedForANewConfiguration();
        whenRulesAreApplied();

        thenNatRulesWritten(3);
        thenNoRetryIsNeeded();
    }

    @Test
    public void shouldWriteNatRulesWhenTheSameConfigurationIsAppliedAgain() throws Throwable {
        givenEthernetInterface("eth0", WAN_STATUS, false);
        givenEthernetInterface("eth1", LAN_STATUS, true);
        givenNetworkManagerInterfaceName("eth0", "eth0");
        givenNetworkManagerInterfaceName("eth1", "eth1");
        givenAutoNatRulesApplier();
        givenConfigurationAppliedAndNatRulesWritten();

        whenConfigurationIsApplied();

        thenNatRulesEventuallyWritten(2);
    }

    @Test
    public void shouldIgnoreChangesMadeToAnAppliedConfiguration() throws Throwable {
        givenEthernetInterface("eth0", WAN_STATUS, false);
        givenEthernetInterface("eth1", LAN_STATUS, true);
        givenNetworkManagerInterfaceName("eth0", "eth0");
        givenNetworkManagerInterfaceName("eth1", "eth1");
        givenAutoNatRulesApplier();
        givenConfigurationAppliedAndNatRulesWritten();
        givenAppliedConfigurationChanged("net.interface.eth1.config.nat.enabled", false);

        whenRulesAreRefreshed();

        thenInterfaceNameNoLongerRequested("eth1", 2);
        thenNatRulesWritten(1);
    }

    @Test
    public void shouldIgnoreRefreshWithoutConfiguration() throws Throwable {
        givenAutoNatRulesApplier();

        whenRulesAreRefreshed();
        whenApplierIsClosed();

        thenNoExceptionOccurred();
        thenNatRulesNeverWritten();
    }

    @Test
    public void shouldIgnoreRefreshAfterClose() throws Throwable {
        givenAutoNatRulesApplier();
        givenApplierClosed();

        whenRulesAreRefreshed();

        thenNoExceptionOccurred();
        thenNatRulesNeverWritten();
    }

    /*
     * Steps
     */

    /*
     * Given
     */

    private void givenEthernetInterface(String interfaceId, String status, boolean isNatEnabled) {
        givenInterface(interfaceId, "ETHERNET", status);
        this.properties.put(String.format("net.interface.%s.config.nat.enabled", interfaceId), isNatEnabled);
    }

    private void givenModemInterface(String interfaceId, String status) {
        givenInterface(interfaceId, "MODEM", status);
    }

    private void givenInterfaceWithoutType(String interfaceId, String status) {
        givenInterface(interfaceId, null, status);
    }

    private void givenNatEnabled(String interfaceId) {
        this.properties.put(String.format("net.interface.%s.config.nat.enabled", interfaceId), true);
    }

    private void givenInterface(String interfaceId, String type, String status) {
        this.interfaceIds.add(interfaceId);
        this.properties.put("net.interfaces", String.join(",", this.interfaceIds));
        if (type != null) {
            this.properties.put(String.format("net.interface.%s.type", interfaceId), type);
        }
        this.properties.put(String.format("net.interface.%s.config.ip4.status", interfaceId), status);
    }

    private void givenNetworkManagerInterfaceName(String interfaceId, String name, String... nextNames)
            throws DBusException {
        when(this.nmDbusConnectorMock.getInterfaceName(interfaceId)).thenReturn(name, nextNames);
    }

    private void givenNetworkManagerNotAvailable() {
        this.isNmDbusConnectorAvailable = false;
    }

    private void givenNetworkManagerQueryFailing() throws DBusException {
        when(this.nmDbusConnectorMock.getInterfaceName(any())).thenThrow(new DBusException("NetworkManager failure"));
    }

    @SuppressWarnings("unchecked")
    private void givenFirewallFailingOnFirstWrite() throws KuraException {
        doThrow(new KuraException(KuraErrorCode.CONFIGURATION_ERROR))
                .doNothing()
                .when(this.linuxFirewallMock)
                .replaceAllNatRules((Set<NATRule>) any(Set.class));
    }

    private void givenFirewallFailingOnSecondWrite() throws KuraException {
        doNothing()
                .doThrow(new KuraException(KuraErrorCode.CONFIGURATION_ERROR))
                .doNothing()
                .when(this.linuxFirewallMock)
                .replaceAllNatRules(any());
    }

    private void givenConfigurationAppliedAndNatRulesWritten() throws KuraException {
        this.applier.apply(this.networkProperties);
        thenNatRulesEventuallyWritten(1);
    }

    private void givenAppliedConfigurationChanged(String key, Object value) {
        this.networkProperties.getProperties().put(key, value);
    }

    private void givenNetworkManagerCallFailing() throws DBusException {
        when(this.nmDbusConnectorMock.getInterfaceName(any()))
                .thenThrow(new DBusExecutionException("NetworkManager call failure"));
    }

    private void givenModemNotExposedByModemManagerOnFirstQuery(String interfaceId) throws DBusException {
        when(this.nmDbusConnectorMock.getInterfaceName(interfaceId))
                .thenThrow(new IllegalStateException("Cannot retrieve modem path"))
                .thenReturn(interfaceId);
    }

    private void givenFirewallBlockingOnWrite() throws KuraException {
        doAnswer(invocation -> {
                    this.firewallWriteStarted.countDown();
                    this.firewallWriteReleased.await(5, TimeUnit.SECONDS);
                    return null;
                })
                .when(this.linuxFirewallMock)
                .replaceAllNatRules(any());
    }

    private void givenConfigurationAppliedAndWritingNatRules() throws InterruptedException {
        this.applier.apply(this.networkProperties);
        assertTrue(this.firewallWriteStarted.await(5, TimeUnit.SECONDS));
    }

    private void givenAutoNatRulesApplier() {
        this.applier = new AutoNatRulesApplier(
                mock(CommandExecutorService.class),
                () -> this.isNmDbusConnectorAvailable ? this.nmDbusConnectorMock : null);
        this.networkProperties = new NetworkProperties(new HashMap<>(this.properties));
    }

    private void givenAutoNatRulesApplierWithShortRetryDelay() {
        this.applier = new AutoNatRulesApplier(
                mock(CommandExecutorService.class), () -> this.nmDbusConnectorMock, SHORT_RETRY_DELAY_MILLIS);
        this.networkProperties = new NetworkProperties(new HashMap<>(this.properties));
    }

    private void givenApplierClosed() {
        this.applier.close();
    }

    private void givenConfigurationAppliedAndRetrying(String interfaceId) throws InterruptedException {
        this.applier.apply(this.networkProperties);
        waitForInterfaceNameRequests(interfaceId, 2);
    }

    /*
     * When
     */

    private void whenRulesAreApplied() throws Throwable {
        try {
            TestUtil.setFieldValue(this.applier, "networkProperties", this.networkProperties);
            this.isAttemptComplete = (Boolean) TestUtil.invokePrivate(this.applier, "applyRules");
        } catch (Exception e) {
            this.occurredException = e;
        }
    }

    private void whenRulesAreAppliedForANewConfiguration() throws Throwable {
        // As AutoNatRulesApplier.apply() does for a new configuration.
        TestUtil.setFieldValue(this.applier, "appliedNames", null);
        whenRulesAreApplied();
    }

    private void whenConfigurationIsApplied() {
        try {
            this.applier.apply(this.networkProperties);
        } catch (Exception e) {
            this.occurredException = e;
        }
    }

    private void whenRulesAreRefreshed() {
        try {
            this.applier.refresh();
        } catch (Exception e) {
            this.occurredException = e;
        }
    }

    private void whenMissingConfigurationIsApplied() {
        try {
            this.applier.apply(null);
        } catch (Exception e) {
            this.occurredException = e;
        }
    }

    private void whenConfigurationWithDisabledModemIsApplied(String interfaceId) {
        this.properties.put(String.format("net.interface.%s.config.ip4.status", interfaceId), DISABLED_STATUS);
        this.networkProperties = new NetworkProperties(new HashMap<>(this.properties));
        this.applier.apply(this.networkProperties);
    }

    private void whenApplierIsClosed() {
        try {
            this.applier.close();
        } catch (Exception e) {
            this.occurredException = e;
        }
    }

    private void whenApplierIsClosedFromInterruptedThread() {
        Thread.currentThread().interrupt();
        this.applier.close();
        // Thread.interrupted() also clears the flag, so that it does not leak into other tests.
        this.wasInterruptFlagRestored = Thread.interrupted();
        this.firewallWriteReleased.countDown();
    }

    /*
     * Then
     */

    private void thenNatRulesWritten(int expectedTimes) throws KuraException {
        verify(this.linuxFirewallMock, times(expectedTimes)).replaceAllNatRules(any());
    }

    private void thenNatRulesEventuallyWritten() throws KuraException {
        thenNatRulesEventuallyWritten(1);
    }

    private void thenNatRulesEventuallyWritten(int expectedTimes) throws KuraException {
        verify(this.linuxFirewallMock, timeout(5000).times(expectedTimes)).replaceAllNatRules(any());
    }

    private void thenNoRetryIsNeeded() {
        assertEquals(Boolean.TRUE, this.isAttemptComplete);
    }

    private void thenRetryIsNeeded() {
        assertEquals(Boolean.FALSE, this.isAttemptComplete);
    }

    private void thenInterfaceNameNeverRequested(String interfaceId) throws DBusException {
        verify(this.nmDbusConnectorMock, never()).getInterfaceName(interfaceId);
    }

    private void thenInterfaceNameRequestedOnlyOnce(String interfaceId) throws InterruptedException {
        thenInterfaceNameNoLongerRequested(interfaceId, 1);
    }

    private void thenInterfaceNameNoLongerRequested(String interfaceId, int expectedTimes)
            throws InterruptedException {
        waitForInterfaceNameRequests(interfaceId, expectedTimes);
        Thread.sleep(NO_MORE_CALLS_WAIT_MILLIS);
        assertEquals(expectedTimes, countInterfaceNameRequests(interfaceId));
    }

    private void thenInterfaceNameNoLongerRequested(String interfaceId) throws InterruptedException {
        thenInterfaceNameNoLongerRequested(interfaceId, countInterfaceNameRequests(interfaceId));
    }

    private void thenNatRulesNeverWritten() throws KuraException {
        verify(this.linuxFirewallMock, never()).replaceAllNatRules(any());
    }

    @SuppressWarnings("unchecked")
    private void thenLastWrittenNatRulesAre(String... expectedRules) throws KuraException {
        ArgumentCaptor<Set<NATRule>> captor = ArgumentCaptor.forClass((Class<Set<NATRule>>) (Class<?>) Set.class);
        verify(this.linuxFirewallMock, atLeastOnce()).replaceAllNatRules(captor.capture());

        Set<String> writtenRules = new HashSet<>();
        for (NATRule rule : captor.getValue()) {
            assertTrue(rule.isMasquerade());
            writtenRules.add(rule.getSourceInterface() + "->" + rule.getDestinationInterface());
        }

        assertEquals(new HashSet<>(Arrays.asList(expectedRules)), writtenRules);
    }

    private void thenNoExceptionOccurred() {
        assertNull(this.occurredException);
    }

    private void thenNullPointerExceptionOccurred() {
        assertTrue(this.occurredException instanceof NullPointerException);
    }

    private void thenInterruptFlagIsRestored() {
        assertTrue(this.wasInterruptFlagRestored);
    }

    private void thenWorkerIsTerminated() throws NoSuchFieldException {
        ScheduledExecutorService worker = (ScheduledExecutorService) TestUtil.getFieldValue(this.applier, "worker");
        assertTrue(worker.isShutdown());
        assertTrue(worker.isTerminated());
    }

    /*
     * Utilities
     */

    // NMDbusConnector.getInterfaceName() is synchronized: verifying it with timeout() or after() would hold the lock of
    // the mock while waiting, blocking the applier.
    private void waitForInterfaceNameRequests(String interfaceId, int minimumTimes) throws InterruptedException {
        final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (countInterfaceNameRequests(interfaceId) < minimumTimes && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        assertTrue(countInterfaceNameRequests(interfaceId) >= minimumTimes);
    }

    private int countInterfaceNameRequests(String interfaceId) {
        return (int) mockingDetails(this.nmDbusConnectorMock).getInvocations().stream()
                .filter(invocation ->
                        "getInterfaceName".equals(invocation.getMethod().getName())
                                && interfaceId.equals(invocation.getArgument(0)))
                .count();
    }

    private static Field getLinuxFirewallInstanceField() throws NoSuchFieldException {
        Field field = LinuxFirewall.class.getDeclaredField("linuxFirewall");
        field.setAccessible(true);
        return field;
    }
}
