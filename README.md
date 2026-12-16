# hubitat-eyzee-gpo

Hubitat drivers for the **EyZEE Zigbee double GPO** (Australian double power point with
power monitoring and RGB backlight, sold by Smart Homes Matter).

The same Tuya module is also sold as the MakeGood MG-GPO02Z and the Sparkelec SGPO2TZ.

| Zigbee model | Manufacturer        |
|--------------|---------------------|
| `TS0601`     | `_TZE284_lq0ffndf`  |
| `TS0601`     | `_TZE200_lq0ffndf`  |

## Drivers

| File | Driver name | Purpose |
|------|-------------|---------|
| `drivers/eyzee-zigbee-2-gang-gpo.groovy` | EyZEE Zigbee 2 Gang GPO | Parent: Zigbee device, power monitoring, settings |
| `drivers/eyzee-child-gpo.groovy` | EyZEE Child GPO | One child per outlet: switch and backlight colours |

## Features

- Each outlet as its own child switch, plus a parent switch that follows Left, Right, Either or Both
- `leftSwitch`, `rightSwitch`, `healthStatus` and `lastCheckin` attributes
- Power (W), voltage (V), current (A) and energy (kWh) for the whole GPO, with change thresholds and `resetEnergy`
- Power-on behaviour per outlet (off, on, previous), child lock, backlight on/off
- Backlight colours per outlet, set on each outlet's device: colour and brightness when on and when off,
  as preferences or with the `setBacklightColour` command (also on the parent for Left, Right or Both)
- `ledOn` / `ledOff` on each outlet show the colours the GPO reports
- Health check that only marks the GPO offline after unanswered pings, confirmed by a final ping
- Backlight brightness only applies when a colour is chosen, not with "Leave as set on the device"
- "Swap outlets" setting if Left and Right are the wrong way round

## Install

1. Drivers Code → New Driver → Import, paste this URL, Import, Save:
   `https://raw.githubusercontent.com/mrfy8/hubitat-eyzee-gpo/main/drivers/eyzee-child-gpo.groovy`
2. Drivers Code → New Driver → Import, paste this URL, Import, Save:
   `https://raw.githubusercontent.com/mrfy8/hubitat-eyzee-gpo/main/drivers/eyzee-zigbee-2-gang-gpo.groovy`
3. On the GPO's device page set Type to **EyZEE Zigbee 2 Gang GPO**, Save Device, then click **Configure**.

Install the child driver first: the parent creates its outlets with it.

## Notes from testing (v1.1, 2026-12-06)

- **Outlets:** DP 1 is the left/top outlet, DP 2 the right/bottom - "Swap outlets" is not needed.
- **USB-C port:** always powered (no on/off), and its draw is **included** in the GPO's power, current
  and energy readings. There is no separate USB-C reading - it can only be seen when both outlets are off.
- **Power, current, voltage:** reported about every 30 seconds while the draw is changing, and only on
  change once it is steady (no report for minutes at a constant load). Treat the last reading as current.
  Checked with a phone charger: 20.1 W at 0.127 A, 234.4 V.
- **Energy:** DP 20 reports the Wh used since its last report, roughly every 10 minutes; the driver keeps
  the running total in kWh. Repeated reports, and replies to a data query, are not counted (v1.3). Checked: 4 Wh reported after about 12 minutes at 16-19 W.
- **Settings read-back:** the GPO does not send its settings when asked (data query). Power-on behaviour,
  child lock, backlight and colours appear once they change or are set from Hubitat.

## Tuya data points

All control and readings use the Tuya cluster (`0xEF00`).

| DP | Type | Meaning |
|----|------|---------|
| 1, 2 | bool | Outlet 1, 2 on/off |
| 16 | bool | Backlight on/off |
| 20 | value | Energy since the last report (Wh) - the driver keeps the running total |
| 21 | value | Current (mA) |
| 22 | value | Power (W × 10) |
| 23 | value | Voltage (V × 10) |
| 29, 30 | enum | Power-on behaviour outlet 1, 2 (0 off, 1 on, 2 previous) |
| 101 | bool | Child lock |
| 107 | raw | Backlight colours (21 bytes, below) |
| 3, 7, 8, 15, 24, 31, 136, 165 | - | Reported but not used |

DP 107 layout: byte 0 is the mode (0 same for both outlets, 1 per outlet), then 10 bytes per outlet
(outlet 1 first): on brightness (1 byte, 0-100), on hue (2 bytes, 0-359), on saturation (2 bytes, 0-1000),
off brightness, off hue, off saturation.

Data point map from the [Zigbee2MQTT MakeGood converter](https://github.com/Koenkk/zigbee-herdsman-converters/blob/master/src/devices/makegood.ts),
checked against this device's own reports.

## Versions

| Driver | Version | Date | Notes |
|--------|---------|------|-------|
| EyZEE Zigbee 2 Gang GPO | 1.0 | 2026-12-06 | Initial |
| EyZEE Child GPO | 1.0 | 2026-12-06 | Initial, copied from Nue Child GPO v2.0 |
| EyZEE Zigbee 2 Gang GPO | 1.1 | 2026-12-06 | Backlight colours moved to the outlets; setBacklightColour; MCU version request before data query |
| EyZEE Child GPO | 1.1 | 2026-12-06 | Backlight colour preferences and setBacklightColour command; ledOn / ledOff |
| EyZEE Zigbee 2 Gang GPO | 1.2 | 2026-12-07 | Outlets found by number (-1 / -2) whatever their network ID prefix; Configure only creates missing outlets |
| EyZEE Zigbee 2 Gang GPO | 1.3 | 2026-12-17 | Repeated energy reports not counted twice; malformed Tuya messages skipped; error logged when an outlet's child is missing |
| EyZEE Child GPO | 1.2 | 2026-12-17 | Brightness settings say they only apply when a colour is chosen |
