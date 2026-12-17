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
package org.eclipse.kura.linux.net.iptables;

import static org.junit.Assert.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.eclipse.kura.core.linux.executor.LinuxExitStatus;
import org.eclipse.kura.executor.Command;
import org.eclipse.kura.executor.CommandExecutorService;
import org.eclipse.kura.executor.CommandStatus;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

public class LinuxFirewallSingletonTest {

    private static final int THREADS = 8;

    private final CommandExecutorService executorService = mock(CommandExecutorService.class);
    private final ExecutorService threads = Executors.newFixedThreadPool(THREADS);
    private final Set<LinuxFirewall> instances = Collections.newSetFromMap(new IdentityHashMap<>());
    private Object originalInstance;

    @Before
    public void setUp() throws Exception {
        this.originalInstance = getInstanceField().get(null);
        getInstanceField().set(null, null);
    }

    @After
    public void tearDown() throws Exception {
        this.threads.shutdownNow();
        getInstanceField().set(null, this.originalInstance);
    }

    @Test
    public void shouldCreateOnlyOneInstanceWhenRequestedConcurrently() throws Exception {
        givenSlowCommands();

        whenInstanceIsRequestedConcurrently();

        thenInstancesAre(1);
    }

    private void givenSlowCommands() {
        when(this.executorService.execute(any())).thenAnswer(invocation -> {
            Thread.sleep(1);
            return new CommandStatus(new Command(new String[] {}), new LinuxExitStatus(0));
        });
    }

    private void whenInstanceIsRequestedConcurrently() throws Exception {
        final CyclicBarrier start = new CyclicBarrier(THREADS);
        final List<Future<LinuxFirewall>> results = new ArrayList<>();
        for (int i = 0; i < THREADS; i++) {
            results.add(this.threads.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return LinuxFirewall.getInstance(this.executorService);
            }));
        }
        for (final Future<LinuxFirewall> result : results) {
            this.instances.add(result.get(30, TimeUnit.SECONDS));
        }
    }

    private void thenInstancesAre(int expectedCount) {
        assertEquals(expectedCount, this.instances.size());
    }

    private static Field getInstanceField() throws NoSuchFieldException {
        final Field field = LinuxFirewall.class.getDeclaredField("linuxFirewall");
        field.setAccessible(true);
        return field;
    }
}
