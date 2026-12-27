# Telemetry menu and drone radar

## Status

Draft implementation in progress.

Implemented in the first code slice:
- Persisted **Telemetry source**, **Discover new telemetry**, and **Radar mode** settings, with a separate Telemetry left-menu destination.
- A bounded, source-scoped telemetry discovery registry with stable ordering and stale-value detection.
- A deterministic channel-switch transaction core with the two 2-second windows, serialized requests, and rollback to the original VTX/VRX channel. The old video lock must remain lost for 120 ms before the VRX retunes, filtering short decoder dropouts; a failed target retune also attempts to restore the original receiver channel.
- A pure radar geometry core that converts phone/drone GPS positions and a display-remapped Android rotation matrix into screen-space guidance, correcting true-north GPS bearings for local magnetic declination (east-positive declination is subtracted), with bounded distance gain and a shared 20 m position/size/opacity transition.
- A CRC-checked CRSF telemetry decoder for GPS, battery, link-statistics, attitude, flight-mode, vario, barometric-altitude, airspeed, RPM, temperature, and per-cell voltage frames, including resynchronization after corrupt frames.
- An ELRS TX Backpack Wi-Fi UDP receiver: it listens on the Backpack's default telemetry destination port 14550, unwraps MSPv2 function 0x0011 (`MSP_ELRS_BACKPACK_CRSF_TLM`), validates the MSP checksum, then decodes the encapsulated CRSF frames. The listener is started only while the app is foregrounded and Backpack telemetry is needed by discovery or radar.
- A lifecycle-bound Android radar sensor adapter: requests coarse/fine location only while radar is enabled, listens to the rotation-vector sensor, remaps orientation for the current display rotation, applies Android GeomagneticField declination to reconcile true-north GPS bearings with magnetic sensor orientation using the east-positive declination convention, and rejects stale/inaccurate location, stale drone telemetry, and unreliable orientation samples.
- A lightweight radar overlay above the video SurfaceView. It draws range rings and direction guidance, expands the dot to the radar diameter while approaching the 20 m threshold, and hides with the menu or when radar is disabled. Location permission denial does not repeatedly trigger permission prompts.
- Betaflight VTX-table band request/response parsing (`MSP_VTXTABLE_BAND`, command 137), including channel-frequency extraction, plus an `MSP_SET_VTX_CONFIG` (command 89) MSPv1 frame builder for API 1.42+. The setter includes the explicit 1-based band/channel/frequency extension and preserves current power, pit-mode, low-power-disarm, and pit-mode-frequency settings. An incremental, bounded MSPv1 response parser and serialized request/response client now handle fragmented/multiple frames, checksum errors, MSP error responses, command matching, and timeouts over an injected byte-transport interface. A VTX-table client now reads API version, current VTX configuration, and every band; a resolver maps app channels only when the FC's actual table frequency matches exactly; a transaction adapter connects this client to the existing channel-switch state machine and a caller-supplied receiver-retune function. These protocol components are tested but are not connected to a concrete live FC transport.
- Unit tests for registry filtering/freshness/bounds, channel-switch sequencing/timeouts/rollback (including failed-retune recovery), radar bearing/near-range geometry including magnetic-declination correction, CRSF frame parsing including standalone vario, all three barometer payload variants, RPM, temperature, per-cell voltage, and signed RSSI, Betaflight VTX-table response parsing, and exact VTX command framing/checksum; Robolectric tests for Telemetry defaults, source-Off behaviour, and expanded discovery.

Not implemented yet:
- ELRS Backpack Bluetooth transport and HDZero telemetry transport adapters. The Backpack Wi-Fi receiver defaults to UDP port 14550; the Telemetry page now exposes a validated, persisted local listen-port setting that must match the TX Backpack's configured destination port.
- A concrete Betaflight MSP connection and live VTX-table discovery. The protocol layer now includes a bounded incremental MSPv1 frame parser, a serialized request/response client over `BetaflightMspByteTransport`, fresh VTX-table discovery, exact-frequency channel resolution, and a `ChannelSwitchControl` adapter. The app still has no verified concrete byte transport to the FC, so the UI cannot instantiate this adapter and live discovery/writes remain unavailable. The stock TX Backpack Wi-Fi UDP listener is not a generic MSP command tunnel: upstream firmware routes received UDP payloads through its MAVLink GCS parser, while CRSF telemetry is broadcast outward. Therefore the app must not send MSP commands to the telemetry UDP port and assume they reach Betaflight.
- The Channels page now handles long-press on an individual band/channel tile: it selects that exact band/channel and calls the activity. The activity explicitly reports that aircraft VTX control is unavailable; it does not retune the SDR independently or claim a successful coordinated switch. Wiring the transaction to a verified FC MSP transport and the existing `Engine.watch()` receiver-tuning path (including coordinated rollback) remains outstanding.
- HDZero's existing VRX data-link status packet is now exposed to the telemetry registry (FC name, VTX format code, raw temperature level, font/camera IDs, FC-lock and aspect-ratio codes, firmware version). HDZero GPS/position ingestion is still not connected, so the radar currently has a usable drone-position input only when the selected ELRS Backpack feed provides CRSF GPS.
- Hardware validation of compass/orientation sign conventions and the overlay's visual placement is still required.

CRSF decoding follows the current ExpressLRS/Betaflight frame definitions: VARIO is vertical speed only (not altitude); BARO_ALTITUDE supports altitude-only, Betaflight's logarithmically packed 1-byte vertical speed, and the ELRS signed 16-bit vertical-speed variant; RSSI byte magnitudes are presented as negative dBm values.

The radar path is wired for a valid ELRS CRSF GPS feed plus Android location/orientation permissions. Channel-tile long-press selection is wired, but it currently stops with an explicit unsupported-transport message; end-to-end channel switching is not operational.

## Goals

- Add a dedicated **Telemetry** destination to the left settings menu.
- Normalize telemetry from ELRS Backpack and HDZero into one source-independent model.
- Make discovered telemetry parameters visible in a live, expandable list.
- Allow the user to change the aircraft VTX band/channel through Betaflight from the channel UI, with the VRX retuning to the same target when the current video signal drops.
- Add an optional round radar overlay to the FPV feed that guides the user to point the device's screen-normal axis toward the drone.

## Settings layout

Create a separate left-side menu entry named **Telemetry**. Its right-side settings are ordered as follows:

1. **Telemetry source** — single-choice setting with:
   - **Off** — disable telemetry ingestion and telemetry-dependent UI.
   - **ELRS Backpack** — receive telemetry through an ELRS Backpack using either its Wi-Fi or Bluetooth connection.
   - **HDZero** — consume telemetry received by the HDZero VRX while fpvDROID is operating in HDZero mode.

2. **Discover new telemetry** — on/off setting.
   - When enabled, populate a list with telemetry parameters actually observed from the selected source.
   - The list is expandable/collapsible and is **expanded by default** while discovery is enabled.
   - Show useful parameter identity and current value/unit when available. Distinguish parameters that have been seen from parameters that currently have a fresh value.
   - Discovery must not fabricate unsupported parameters. Preserve stable ordering where possible and update values in place as packets arrive.
   - When disabled, stop discovery work; retain or clear the displayed list consistently with the app's existing settings conventions. Do not silently continue scanning in the background.

3. **Radar mode** — on/off setting.
   - Off by default.
   - When enabled and the required location/orientation data are valid, show a circular radar overlay on the FPV feed.
   - If the selected telemetry source does not provide a valid drone position, keep radar unavailable and show a clear unavailable/stale state rather than displaying a misleading direction.

## Betaflight VTX protocol findings

The app now has a read-only parser and MSPv1 request builder for `MSP_VTX_CONFIG` (command 88). It exposes the FC's raw band/channel indices, current frequency, device readiness, and optional VTX-table counts. The raw indices are deliberately not mapped to fpvDROID's channel list until the FC's own VTX table has been retrieved and validated.

**Correction to the earlier protocol note:** current Betaflight `src/main/msp/msp.c` handles `MSP_SET_VTX_CONFIG` (command 89) as a band/channel setter. The API 1.42+ payload starts with the legacy encoded band/channel value, followed by the existing power, pit-mode, low-power-disarm, and pit-mode-frequency fields; its extension then carries the explicit 1-based band, channel, and frequency. The current `BetaflightVtxCommand` encoder follows those offsets and preserves the existing settings. The FC resolves the explicit band/channel through its own VTX table when a non-zero band is supplied. This is not a generic command for every firmware/VTX combination: verify API version, table availability, table contents, and device readiness before sending it.

Consequences:
- Reading the current VTX configuration and VTX-table bands is implemented as separate, test-covered protocol components.
- The API 1.42+ command 89 frame builder and checksum are implemented and covered by tests. A live FC transport and end-to-end response/error handling are still missing.
- The Backpack telemetry UDP listener remains receive-only. Its MAVLink GCS receive path is not a Betaflight MSP command tunnel.
- Until a verified FC transport is integrated, the UI must not claim that a VTX channel change was sent or succeeded.

Reference: [Betaflight MSP Protocol Reference](https://betaflight.com/docs/development/MSP-Protocol-Reference-Dev), and current [Betaflight MSP implementation](https://github.com/betaflight/betaflight/blob/master/src/main/msp/msp.c), commands 88 and 89.

## Channel selection and Betaflight/VRX coordination

Add channel switching to the existing channel-selection UI; do not create a duplicate channel picker in the Telemetry settings.

- On the existing **Channels screen**, **long-pressing a specific band/channel tab directly selects that exact band/channel**. Do not open a picker or additional selection dialog. Do not assign this action to the general Channels tab.
- Selecting a target band and channel sends a command to the flight controller through the existing Betaflight communication link so Betaflight changes the aircraft VTX to that exact band/channel.
- The command must use the supported Betaflight VTX configuration/control interface already available to the app (for example, the appropriate MSP VTX configuration path for the detected VTX type). Do not assume every VTX table or protocol supports remote changes; validate capability and report unsupported/error states.
- Coordinate the VRX retune with the aircraft change using two consecutive 2-second windows: after commanding Betaflight to change the aircraft VTX, wait up to 2 seconds for the current video signal to drop; only after detecting that expected drop, retune the VRX to the exact requested band/channel and wait up to an additional 2 seconds for video to return. If video does not return within that second window, roll back both sides: retune the VRX to the original band/channel and send the original band/channel back to the aircraft VTX through Betaflight.
- Preserve the requested target as one atomic band+channel pair. Never update band and channel independently in a way that could briefly tune to an unintended frequency.
- Avoid retuning the VRX on arbitrary transient dropouts. Associate the expected signal loss with a user-initiated channel-change request and require the unlocked state to persist for 120 ms; a returning lock resets this confirmation timer. The signal-drop detection window is at most 2 seconds after the Betaflight command; if stable loss is not confirmed in time, abort the transition and restore/retain the original VTX/VRX channel. After VRX retuning, allow at most another 2 seconds for video reacquisition; if it fails, restore the original VRX channel and command the original VTX band/channel through Betaflight. Clear the pending target after success or rollback.
- If the VRX cannot be controlled programmatically, expose that limitation clearly; do not claim automatic matching. Keep manual VRX operation possible.
- Show the requested target and the actual/confirmed state separately where the hardware exposes confirmation. Do not report success merely because a command was sent.
- Prevent repeated long-presses or duplicate UI events from flooding MSP/VRX commands. Disable or serialize channel changes while one is pending.
- The feature changes VTX/VRX tuning only. It must not change flight channels, receiver control link frequencies, or ELRS RF settings.

### Channel-switch sequence

1. User opens the existing **Channels** screen and long-presses the specific **band/channel tab**. That gesture directly selects the tab's exact band/channel; no picker or additional dialog opens.
2. Validate that the selected VTX and VRX support the requested frequency and that the Betaflight control link is available. Save the original band/channel as the rollback target.
3. Record the pending target band/channel and send the Betaflight VTX change command.
4. Wait up to **2 seconds** for the old video signal to drop. If it does not drop in that window, abort the transition, restore/retain the original VTX/VRX channel, report failure, and clear the pending state.
5. Once the expected signal drop is detected, retune the VRX to the exact requested band/channel.
6. Wait up to an **additional 2 seconds** for video to return / lock on the new channel.
7. If video returns in time, confirm completion using the available VRX/FC state or observed video lock. If it does not, roll back: retune the VRX to the original band/channel and send that original band/channel to the aircraft VTX through Betaflight. Report the failed change and rollback result.

The implementation must verify the actual Betaflight MSP command semantics and HDZero/other VRX control API before coding; the sequence above is the required behaviour, not an assertion that all hardware exposes the same control surface.

## ELRS Backpack transport compatibility

Keep Wi-Fi and Bluetooth as transport choices under the single **ELRS Backpack** source. Do not assume both are available on every Backpack firmware:
- Upstream ExpressLRS documents Backpack **Wi-Fi telemetry over UDP**; CRSF telemetry forwarding over UDP is supported by TX Backpack firmware 1.5.6 and later.
- Current upstream ExpressLRS documentation lists Backpack telemetry forwarding as Off / ESPNOW / Wi-Fi; it documents CRSF-over-UDP from TX Backpack firmware 1.5.6+, but does not document a general-purpose BLE CRSF telemetry service. The separately documented BLE Joystick mode is simulator input, not telemetry. Treat Bluetooth telemetry as unavailable unless a specific vendor firmware and GATT wire protocol are identified and tested; do not infer support from BLE Joystick or vendor-specific modes.
- Do not interpret the Backpack's Wi-Fi firmware-update mode as a telemetry/control socket. Connect only through the documented telemetry/GCS mode and protocol.
- The TX Backpack firmware's current UDP receive path is specifically `ProcessMAVLinkFromGCS`; it is not an inbound CRSF/MSP command bridge. The phone-to-flight-controller VTX command path therefore needs a separately verified transport (for example, a supported handset/CRSF bridge or a direct FC connection). Do not implement channel switching over the telemetry-only UDP broadcast path.

References:
- https://www.expresslrs.org/software/mavlink/
- https://www.expresslrs.org/software/backpack-telemetry/
- https://github.com/betaflight/betaflight/blob/master/src/main/msp/msp.c (MSP_SET_VTX_CONFIG handling)
- https://www.expresslrs.org/software/backpack-telemetry/
- https://github.com/ExpressLRS/ExpressLRS/blob/master/src/lib/CONFIG/config.h

## Telemetry architecture

Introduce a source-neutral telemetry model between transport adapters and UI/features.

- **ELRS Backpack adapter:** support Backpack connectivity over Wi-Fi or Bluetooth. Treat these as transport choices for the same ELRS source, not as separate telemetry sources in the setting. Reuse an existing connection if one is already established; do not assume both transports are available simultaneously.
- **HDZero adapter:** consume telemetry already received by the HDZero VRX in HDZero mode. Do not create a second independent receiver connection for this path.
- **Off:** stop/disable source ingestion and mark values unavailable.
- Normalize parameter identity, value, unit, source, receive timestamp, and freshness/validity metadata.
- Keep transport parsing out of settings and overlay code. Features should subscribe to the normalized model.
- Handle disconnects, malformed packets, missing fields, stale values, and source changes without crashing or retaining a previous source's values as current.
- Avoid unbounded parameter registries or per-packet UI updates. Coalesce UI updates to an appropriate display cadence.

## Discovery list behaviour

- Populate entries only after a parameter is observed.
- Display a readable parameter name, current value, and unit when known; expose the raw identifier as secondary diagnostic information when a friendly name is unavailable.
- Indicate stale/no-current-value state using timestamps or a freshness policy.
- Keep the list expanded by default on first enable; allow the user to collapse it.
- Changing source clears or invalidates values belonging to the previous source before new-source values are shown.
- Discovery is observational; it must not transmit configuration changes to the flight controller or Backpack.

## Radar geometry and sensor requirements

The radar represents the angular relationship between the device's pointing axis and the drone:

- Obtain the user's position from Android location services (latitude/longitude; altitude only when sufficiently reliable).
- Obtain the drone position from normalized telemetry. A valid drone GPS position is a hard prerequisite.
- Use Android's fused device orientation/rotation-vector facilities for absolute orientation. A gyroscope alone provides angular velocity and drifts; GPS plus gyro alone cannot provide a reliable absolute compass heading. Use magnetometer correction where available and account for sensor accuracy / magnetic interference.
- Compute the drone bearing and elevation in a local coordinate frame, then compare that direction with the device's screen-normal axis (the axis perpendicular to the display).
- The radar dot indicates the angular correction needed to align that axis with the drone. Moving/turning the device in the indicated direction should move the dot toward the radar centre. Define and document the sign convention so yaw and pitch corrections are not inverted.
- Use a bounded, monotonic distance-dependent gain so the guidance becomes more sensitive as range increases, but clamp it to a reasonable maximum to avoid unstable or excessively amplified movement. Keep gain separate from the underlying physical bearing/elevation calculation.
- Filter noisy GPS/orientation samples and reject impossible jumps. Expose a no-fix, low-accuracy, stale-telemetry, and unavailable-sensor state rather than rendering a confident but incorrect direction.

## Near-range dot transition

Use the requested **20 m** threshold for the visual transition:

- At ranges greater than 20 m, show the guidance dot in its normal radar position and size.
- As range approaches and crosses below 20 m, animate these properties together: the dot expands toward the radar's full diameter, moves toward the radar centre, and fades to fully transparent.
- Above 20 m, reverse the transition so the dot contracts, returns to its guidance position, and fades back in.
- Drive the three properties from one normalized transition progress so they remain synchronized.
- Add a small distance hysteresis / temporal filtering around 20 m to prevent GPS noise from repeatedly toggling the animation.
- Clamp the dot to the radar bounds and keep the transition independent of telemetry packet rate.

## Lifecycle, performance, and safety

- Radar mode must not request location or sensor updates while disabled.
- Use the least demanding location update rate that still provides responsive guidance; release location and sensor listeners when the overlay is disabled, the screen is inactive, or the feature is otherwise not visible.
- Respect Android runtime permissions and gracefully handle denied/revoked location permission.
- Do not let stale drone coordinates or stale phone location produce a valid-looking direction.
- Keep overlay rendering lightweight and independent of video decoding/render timing.
- The radar is an orientation aid, not a flight-control or navigation command. It must not send control inputs to the aircraft.
- Channel changes are explicit user-initiated VTX/VRX operations; never trigger them automatically from radar, telemetry discovery, or arbitrary signal loss.

## Initial implementation milestones

1. Add the Telemetry menu destination and the three settings with persisted defaults (source Off, discovery Off, radar Off).
2. Add the normalized telemetry data model and source adapter interfaces.
3. Connect ELRS Backpack Wi-Fi/Bluetooth ingestion and HDZero-mode VRX telemetry ingestion, reusing existing transport paths where present.
4. Implement discovery registry/list and freshness handling.
5. Implement direct selection by long-pressing a specific band/channel tab within the Channels screen, the Betaflight VTX band/channel command, and coordinated VRX retune with a 2-second signal-drop timeout, a further 2-second reacquisition timeout, and rollback to the original VTX/VRX channel on failure.
6. Implement radar sensor/location lifecycle, bearing/elevation geometry, and the synchronized 20 m dot transition.
7. Add unit tests for normalization, source switching, freshness, channel target validation and switch-state transitions, coordinate transforms, axis/sign conventions, distance gain clamping, and transition progress; add UI tests for menu ordering, default states, expanded discovery list, long-press direct band/channel selection, and radar visibility.
8. Validate on real hardware. In particular, verify ELRS Backpack Wi-Fi/Bluetooth compatibility, HDZero VRX telemetry availability in HDZero mode, Betaflight VTX control for supported VTX hardware, and programmatic VRX retuning. Do not mark the feature complete based only on mocks.

## Acceptance criteria

- The left menu contains a distinct **Telemetry** entry.
- The right panel presents **Telemetry source**, **Discover new telemetry**, then **Radar mode**, in that order.
- Source options are exactly **Off**, **ELRS Backpack**, and **HDZero**.
- ELRS Backpack can use Wi-Fi or Bluetooth; HDZero uses VRX telemetry in HDZero mode.
- Enabling discovery populates an expanded list from observed parameters only.
- Long-pressing a specific **band/channel tile within the Channels screen** directly selects that exact band/channel, with no picker or additional dialog. Sending the corresponding Betaflight VTX change command remains blocked until a verified FC MSP transport is integrated.
- After the Betaflight VTX command, the app waits up to 2 seconds for the old signal to drop, then retunes the VRX to the requested band/channel and waits up to an additional 2 seconds for video to return. If either transition fails, the app restores the original VRX channel and sends the original band/channel back to the VTX through Betaflight.
- The channel-switch operation is serialized, never mistakes arbitrary signal loss for a requested retune, and uses explicit 2-second drop/reacquisition timeouts with rollback to the original VTX/VRX channel when the new video signal does not return.
- Radar is off by default and only presents direction when phone location, device orientation, and drone position are valid and fresh.
- The radar dot points toward the correction needed to align the device screen-normal axis with the drone.
- The dot's size, position, and opacity transition together around 20 m and reverse above 20 m without threshold flicker.
- Disabling radar releases sensor/location resources; disabling telemetry source stops ingestion.
- Tests cover source changes, stale/missing data, sensor/permission failures, channel-switch sequencing/timeouts, geometry, and near-range animation.


### HDZero data-link status telemetry

- The native HDZero decoder already receives the VTX status packet alongside OSD characters. The radio status now exposes its documented fields: FC name, video-format code, raw VTX temperature level, OSD font ID, camera ID, FC-lock status code, aspect-ratio code, and three-part firmware version.
- When **HDZero** is selected as the telemetry source and discovery is enabled, these fields are published to the bounded telemetry registry. Numeric status codes remain raw because the current decoder documentation does not define their complete value mappings; the temperature field is explicitly a level, not degrees Celsius.
- This is VTX/data-link metadata, not a replacement for flight-controller GPS, battery, or other CRSF telemetry. The HDZero OSD character grid is still not semantically decoded into arbitrary user-configured OSD fields. The temperature value is a raw level, not degrees Celsius; all other numeric status codes are kept raw until their full mappings are verified.
