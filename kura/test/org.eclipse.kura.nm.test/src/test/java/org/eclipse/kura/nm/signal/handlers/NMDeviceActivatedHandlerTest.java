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
package org.eclipse.kura.nm.signal.handlers;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import org.eclipse.kura.nm.enums.NMDeviceState;
import org.freedesktop.dbus.exceptions.DBusException;
import org.freedesktop.dbus.types.UInt32;
import org.freedesktop.networkmanager.Device;
import org.junit.Test;

public class NMDeviceActivatedHandlerTest {

    private final Runnable action = mock(Runnable.class);
    private final NMDeviceActivatedHandler handler = new NMDeviceActivatedHandler(this.action);

    @Test
    public void shouldRunTheActionWhenADeviceIsActivated() throws DBusException {
        whenDeviceStateChangesTo(NMDeviceState.NM_DEVICE_STATE_ACTIVATED);

        thenActionIsRun();
    }

    @Test
    public void shouldIgnoreTheOtherDeviceStates() throws DBusException {
        whenDeviceStateChangesTo(NMDeviceState.NM_DEVICE_STATE_CONFIG);
        whenDeviceStateChangesTo(NMDeviceState.NM_DEVICE_STATE_IP_CONFIG);
        whenDeviceStateChangesTo(NMDeviceState.NM_DEVICE_STATE_FAILED);

        thenActionIsNotRun();
    }

    private void whenDeviceStateChangesTo(NMDeviceState state) throws DBusException {
        this.handler.handle(new Device.StateChanged(
                "/org/freedesktop/NetworkManager/Devices/1",
                NMDeviceState.toUInt32(state),
                new UInt32(0),
                new UInt32(0)));
    }

    private void thenActionIsRun() {
        verify(this.action).run();
    }

    private void thenActionIsNotRun() {
        verify(this.action, never()).run();
    }
}
