# Cellular Configuration

If it is not configured, the cellular interface is presented on the interface list either by modem USB address, or if serial modem is used, by modem name. This 'fake' interface name is replaced by 'proper' interface name (e.g., ppp0) when the first modem configuration is submitted.

The cellular interface should be configured by first enabling it in the **TCP/IP** tab, and then setting the **Cellular** tab. Note that the cellular interface can only be set as _WAN using DHCP_ or *Not Managed*. The cellular interface configuration options are described below.

## Cellular Configuration

The **Cellular** tab contains the following configuration parameters:

- **Model**: specifies the modem model.

- **Network Technology**: describes the network technology used by this modem.
    - HSDPA
    - EVDO

- **Modem Identifier**: provides a unique name for this modem.

- **Interface #**: provides a unique number for the modem interface (e.g., an interface # of 0 would name the modem interface ppp0).

- **Dial String**[^1]: instructs how the modem should attempt to connect. Typical dial strings are as follows:
    - HSPA modem: atd&ast;99&ast;&ast;&ast;1#
    - EVDO/CDMA modem: atd#777

- **APN**: defines the modem access point name.

    This parameter is mandatory for standard profiles and optional for generic ones. 
    If a value is filled, the APN value is explicitly configured. In the case of generic profiles, if left empty, the APN is automatically retrieved as described in [APN automatic configuration](#apn-automatic-configuration).

    To avoid misconfiguration issues, it is strongly recommended to set it manually.
  
    !!! note
        **APN value configuration**

        A good practice is to set the interface status to **Disabled** and then **Enable For WAN** when the APN is explicitly set. NetworkManager, indeed, will fallback to the default value if a wrong APN is specified, causing misleading behaviors. This does not happen if the interface is disabled and re-enabled after APN changes.

- **Auth Type**: specifies the authentication type.
    - None
    - Auto
    - CHAP
    - PAP

- **Username**: supplies the username; disabled if no authentication method is specified.

- **Password**: supplies the password; disabled if no authentication method is specified.

- **Modem Reset Timeout**: sets the modem reset timeout in minutes. If set to a non-zero value, the modem is reset after n consecutive minutes of unsuccessful connection attempts. If set to zero, the modem keeps trying to establish a PPP connection without resetting. The default value is 5 minutes.

- **Reopen Connection on Termination**[^1]: sets the _persist_ option of the PPP daemon that specifies if PPP daemon should exit after connection is terminated. Note that the _maxfail_ option still has an effect on persistent connections.

- **Connection Attempts Retry Delay**[^1]: Sets the _holdoff_ parameter to instruct the PPP daemon on how many seconds to wait before re-initiating the link after it terminates. This option only has any effect if the persist option (Reopen Connection on Termination) is set to true. The holdoff period is not applied if the link was terminated because it was idle. The default value is 1 second.

- **Connection Attempts**[^1]: sets the _maxfail_ option of the PPP daemon that limits the number of consecutive failed PPP connection attempts. The default value is 5 connection attempts. A value of zero means no limit. The PPP daemon terminates after the specified number of failed PPP connection attempts and restarts by the _ModemMonitor_ thread.  

- **Disconnect if Idle**[^1]: sets the _idle_ option of the PPP daemon, which terminates the PPP connection if the link is idle for a specified number of seconds. The default value is 95 seconds. To disable this option, set it to zero.

- **Active Filter**[^1]: sets the _active-filter_ option of the PPP daemon. This option specifies a packet filter _(filter-expression)_ to be applied to data packets in order to determine which packets are regarded as link activity, and thereby, reset the idle timer. The _filter-expression_ syntax is as described for tcpdump(1); however, qualifiers that do not apply to a PPP link, such as _ether_ and _arp_, are not permitted. The default value is _inbound_. To disable the _active-filter_ option, leave it blank.

- **LCP Echo Interval**: sets the _lcp-echo-interval_ option of the PPP daemon. If set to a positive number, the modem sends LCP echo request to the peer at the specified number of seconds. To disable this option, set it to zero. This option may be used with the _lcp-echo-failure_ option to detect that the peer is no longer connected.

- **LCP Echo Failure**: sets the _lcp-echo-failure_ option of the PPP daemon. If set to a positive number, the modem presumes the peer to be dead if a specified number of LCP echo-requests are sent without receiving a valid LCP echo-reply. To disable this option, set it to zero.

#### APN automatic configuration

Kura always enables the [NetworkManager `gsm.auto-config` option](https://networkmanager.dev/docs/api/latest/settings-gsm.html) on the cellular connection. When the **APN**, **Username** and **Password** fields are all empty, NetworkManager retrieves the connection parameters as follows:

1. It waits until the modem is registered to the cellular network.
2. It reads the operator code (MCC + MNC) of the registered network from ModemManager.
3. It searches the [Mobile Broadband Provider Info](https://gitlab.gnome.org/GNOME/mobile-broadband-provider-info) database for an operator with that code and takes the first APN marked for `internet` usage.
4. It uses that APN, together with the username and password stored in the database for it, to establish the data connection. If the database entry has a blank APN, the subscription's default APN is used.

If the operator code cannot be determined, or the database has no matching `internet` APN, the connection attempt fails with an *APN not found* error in the NetworkManager logs. In this case, set the APN manually.

If any of the **APN**, **Username** or **Password** fields is filled, NetworkManager disables the automatic configuration and uses only the values set in Kura. For example, if you set only a username, the connection uses that username with an empty APN instead of retrieving the APN from the database. To use the automatic configuration, leave all three fields empty.

!!! note
    The automatic configuration requires NetworkManager 1.22 or later and the `mobile-broadband-provider-info` package installed on the device. The database may be outdated or may list several APNs for the same operator (for example, for different subscription plans or for M2M/IoT SIMs). Check that the retrieved APN is the right one for your SIM, or set the APN manually.

!!! note
    **Cellular Reconnection Management**

    In specific profiles, cellular reconnections are handled by the _pppd_ daemon using the parameters described above. In generic profiles, this responsibility is delegated to ModemManager and NetworkManager. In this case, a connection attempt is made when the configuration is applied, when the modem has been reset and subsequently every five minutes.

!!! note
    **Initial EPS Bearer IP Type Configuration**

    For some mobile network operators, it may be necessary to explicitly set the IP type of the initial EPS bearer. Since this operation is not currently supported by ESF, the user must configure it manually by running the following command on the device terminal:

    ```shell
    mmcli --3gpp-set-initial-eps-bearer-settings="apn=''" -m 0
    ```

### GPS

![](./images/IMG-14-10-2024-11-27-34.png)

The **GPS** tab allows the user to enable or disable the GPS module provided by the cellular modem. The available properties are:

- **Enable GPS**: enables GPS module for the selected modem.
- **GPS Mode** ([generic profiles](../../getting-started/install-kura/#installer-types) only): specifies the GPS mode.
    - `UNMANAGED`: the GPS device of the modem will be setup but not directly managed, therefore freeing the serial port for other services to use. This can be used in order to perform the setup of the GPS and then have another service (like `gpsd`) parse the NMEA strings in order to extract the position informations.
    - `MANAGED_GPS`: the GPS device of the modem will be setup and directly managed (typically by ModemManager) therefore the serial port won't be available for other services to use.

!!! note "GPS modes availability"
    GPS modes available for the modem are dependent on the modem model, modem firmware version and _ModemManager_ version installed on the system. Some modes may not be selectable if the modem does not support them.

    For ["device-specific profiles"](../../getting-started/install-kura/#installer-types) the GPS mode is not available and implicitly set to `UNMANAGED`.

Therefore, to use the GPS module provided by the cellular modem with Kura's _PositionService_, the following considerations should be taken into account:

- The _PositionService_ should be enabled. Serial settings of the _PositionService_ should not be changed; it will be redirected to the modem GPS port automatically.
- To use the `gpsd` and `serial` _PositionService_ providers with the GPS module provided by the cellular modem, the GPS mode should be set to `UNMANAGED`.
- To use the `modemmanager` _PositionService_ provider with the GPS module provided by the cellular modem, the GPS mode should be set to `MANAGED_GPS`.

Refer to the [Position Service](../core-services/position-service.md) section for more information.

# Cellular Linux Configuration

This section describes the changes applied by Kura at the Linux networking configuration. Please read the following note before proceeding with manual changes of the Linux networking configuration.

!!! warning
    It is **NOT** recommended performing manual editing of the Linux networking configuration files when the gateway configuration is being managed through Kura. While Linux may correctly accept manual changes, Kura may not be able to interpret the new configuration resulting in an inconsistent state.

When the cellular configuration is submitted, Kura generates peer and chat scripts used by the PPP daemon to establish a PPP connection. Examples of these scripts for HSPA and EVDO modems are shown below.

### Example Peer Script for HSPA Modem

```shell
921600
unit 0
logfile /var/log/HE910-D_2-1.5
debug
connect 'chat:v:f /etc/ppp/scripts/chat_HE910-D_2-1.5'
disconnect 'chat:v:f /etc/ppp/scripts/disconnect_HE910-D_2-1.5'
modem
lock
noauth
noipdefault
defaultroute
usepeerdns
noproxyarp
novj
novjccomp
nobsdcomp
nodeflate
nomagic
idle 95
active-filter 'inbound'
persist
holdoff 1
maxfail 5
connect-delay 1000
```

### Example Chat Script for HSPA Modem

```shell
ABORT	"BUSY"
ABORT	"VOICE"
ABORT	"NO CARRIER"
ABORT	"NO DIALTONE"
ABORT	"NO DIAL TONE"
ABORT	"ERROR"
""	"+++ath"
OK	"AT"
OK	AT+CGDCONT=1,"IP","c1.korem2m.com"
OK	"\d\d\d"
""	"atd-99---1#"
CONNECT	"\c"
```

### Example Peer Script for EVDO Modem

```shell
921600
unit 0
logfile /var/log/DE910-DUAL_1-1.5
debug
connect 'chat:v:f /etc/ppp/scripts/chat_DE910-DUAL_1-1.5'
disconnect 'chat:v:f /etc/ppp/scripts/disconnect_DE910-DUAL_1-1.5'
crtscts
lock
noauth
defaultroute
usepeerdns
idle 95
active-filter 'inbound'
persist
holdoff 1
maxfail 5
connect-delay 10000
```

## Example Chat Script for EVDO Modem

```shell
ABORT	"BUSY"
ABORT	"VOICE"
ABORT	"NO CARRIER"
ABORT	"NO DIALTONE"
ABORT	"NO DIAL TONE"
ABORT	"ERROR"
""	"+++ath"
OK	"AT"
OK	"ATE1V1&F&D2&C1&C2S0=0"
OK	"ATE1V1"
OK	"ATS7=60"
OK	"\d\d\d"
""	"atd#777"
CONNECT	"\c"
```

[^1]: This feature is only available in Eclipse Kura _specific_ profiles. For more informations about the various Kura profiles see [Kura installer types](../getting-started/install-kura.md#installer-types).
