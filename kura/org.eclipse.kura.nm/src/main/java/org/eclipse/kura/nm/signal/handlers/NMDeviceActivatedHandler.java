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
package org.eclipse.kura.nm.signal.handlers;

import java.util.Objects;

import org.eclipse.kura.nm.enums.NMDeviceState;
import org.freedesktop.dbus.interfaces.DBusSigHandler;
import org.freedesktop.networkmanager.Device;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Runs an action when a device is activated. The action is run by a DBus worker
 * thread: it must return immediately and must not throw.
 */
public class NMDeviceActivatedHandler implements DBusSigHandler<Device.StateChanged> {

    private static final Logger logger = LoggerFactory.getLogger(NMDeviceActivatedHandler.class);

    private final Runnable action;

    public NMDeviceActivatedHandler(Runnable action) {
        this.action = Objects.requireNonNull(action);
    }

    @Override
    public void handle(Device.StateChanged s) {
        if (NMDeviceState.fromUInt32(s.getNewState()) == NMDeviceState.NM_DEVICE_STATE_ACTIVATED) {
            logger.debug("Device {} activated", s.getPath());
            this.action.run();
        }
    }
}
