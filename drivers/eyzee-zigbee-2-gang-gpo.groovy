/*
 *  EyZEE Zigbee 2 Gang GPO
 *  Tuya TS0601 double GPO with power monitoring and RGB backlight
 *  (_TZE284_lq0ffndf / _TZE200_lq0ffndf - also sold as MakeGood MG-GPO02Z, Sparkelec SGPO2TZ)
 *
 *  https://github.com/mrfy8/hubitat-eyzee-gpo
 *
 *  All control and readings use the Tuya cluster (0xEF00) data points:
 *     DP 1 / 2     outlet 1 / 2 on-off (bool)
 *     DP 16        backlight on-off (bool)
 *     DP 20        energy increment since last report (Wh)
 *     DP 21        current (mA)
 *     DP 22        power (W x10)
 *     DP 23        voltage (V x10)
 *     DP 29 / 30   power-on behaviour outlet 1 / 2 (enum 0 off, 1 on, 2 previous)
 *     DP 101       child lock (bool)
 *     DP 107       backlight colours (raw, 21 bytes)
 *     DP 3, 7, 8, 15, 24, 31, 136, 165   reported but not used
 *  Power, current, voltage and energy are for the whole GPO (both outlets together).
 *
 *  Children use the "EyZEE Child GPO" driver - install that first.
 *
 *  2026-12-06  v1.0  Initial
 *                    - Per-outlet switching (children) and parent switch that follows
 *                      Left / Right / Either / Both (same as Parent Nue Zigbee 2 Gang GPO)
 *                    - leftSwitch / rightSwitch / healthStatus / lastCheckin attributes,
 *                      same names as the Nue parent so rules and dashboards carry over
 *                    - Power, voltage, current and energy with change thresholds; resetEnergy
 *                    - Power-on behaviour per outlet, child lock, backlight on/off
 *                    - Backlight colours (on / off colour and brightness, single or per outlet)
 *                    - Health check counting unanswered pings (as Nue parent v2.1);
 *                      ping reads Basic cluster application version
 *                    - Replies to Tuya time-sync requests
 *                    - "Swap outlets" setting in case DP 1 turns out to be the right outlet
 *  2026-12-06  v1.1  - Backlight colours moved to the outlets (EyZEE Child GPO v1.1): each
 *                      child holds its own on / off colour and brightness; the parent builds
 *                      the GPO's colour packet from both. Old parent colour settings removed.
 *                    - setBacklightColour command (Left / Right / Both, On / Off, colour,
 *                      brightness) for rules
 *                    - Reported colours pushed to each outlet's ledOn / ledOff attributes
 *                    - Configure and Refresh send the Tuya MCU version request before the
 *                      data query, to get the GPO to send all its current readings
 *  2026-12-07  v1.2  - Outlets found by their number (-1 / -2) whatever the prefix of their
 *                      network ID, so children created under an older Zigbee address (or an
 *                      existing parent moved to a new GPO) still get their switch state
 *                    - Configure only creates an outlet child if none exists for that outlet
 *  2026-12-17  v1.3  - Energy: a repeated DP 20 report, or one re-sent in answer to a data query,
 *                      is no longer added to the total twice
 *                    - Malformed or cut-off Tuya messages are skipped instead of throwing an error
 *                    - setBacklightColour logs an error when the outlet's child is missing
 *
 *  After installing/updating: click Configure once.
 */

import groovy.transform.Field

@Field static final Integer CONFIRM_SECS = 20       // wait for the confirming ping before offline
@Field static final Integer CLUSTER_TUYA = 0xEF00

// Energy repeat checks. Held in memory per device id, not in state: repeats can arrive
// milliseconds apart, before the first one's state has been saved.
@Field static final Long ENERGY_REPEAT_MS = 60000L  // same sequence number and value within this = repeat
@Field static final Long ENERGY_QUERY_MS = 10000L   // a reply this soon after a data query is not new usage
@Field static final Map LAST_ENERGY = new java.util.concurrent.ConcurrentHashMap()
@Field static final Map LAST_QUERY = new java.util.concurrent.ConcurrentHashMap()

@Field static final Map LED_PRESETS = [
    "red"   : [hue: 0,   sat: 1000],
    "orange": [hue: 30,  sat: 1000],
    "yellow": [hue: 60,  sat: 1000],
    "green" : [hue: 120, sat: 1000],
    "cyan"  : [hue: 180, sat: 1000],
    "blue"  : [hue: 240, sat: 1000],
    "purple": [hue: 280, sat: 1000],
    "pink"  : [hue: 320, sat: 1000],
    "white" : [hue: 0,   sat: 0]
]
@Field static final List OLD_LED_SETTINGS = [
    "ledManage", "ledMode", "ledLeftOnColour", "ledLeftOnLevel", "ledLeftOffColour", "ledLeftOffLevel",
    "ledRightOnColour", "ledRightOnLevel", "ledRightOffColour", "ledRightOffLevel"
]
@Field static final List POWER_ON_OPTIONS = [
    ["keep": "Leave as set on the device"], ["off": "Off"], ["on": "On"], ["previous": "Previous state"]
]
@Field static final Map POWER_ON_VALUES = ["off": 0, "on": 1, "previous": 2]

metadata {
    definition(name: "EyZEE Zigbee 2 Gang GPO", namespace: "mr_fy_hubitat", author: "mr_fy",
               importUrl: "https://raw.githubusercontent.com/mrfy8/hubitat-eyzee-gpo/main/drivers/eyzee-zigbee-2-gang-gpo.groovy") {
        capability "Actuator"
        capability "Configuration"
        capability "Refresh"
        capability "Switch"
        capability "Outlet"
        capability "PowerMeter"
        capability "VoltageMeasurement"
        capability "CurrentMeter"
        capability "EnergyMeter"

        attribute "leftSwitch", "enum", ["on", "off"]
        attribute "rightSwitch", "enum", ["on", "off"]
        attribute "healthStatus", "enum", ["online", "offline", "unknown"]
        attribute "lastCheckin", "string"
        attribute "powerOnLeft", "enum", ["off", "on", "previous"]
        attribute "powerOnRight", "enum", ["off", "on", "previous"]
        attribute "childLock", "enum", ["locked", "unlocked"]
        attribute "backlight", "enum", ["on", "off"]
        attribute "ledColours", "string"

        command "childOn", [[name: "Outlet number*", type: "NUMBER", description: "1 = Left, 2 = Right"]]
        command "childOff", [[name: "Outlet number*", type: "NUMBER", description: "1 = Left, 2 = Right"]]
        command "ping"
        command "resetEnergy"
        command "setBacklightColour", [
            [name: "Outlet*", type: "ENUM", constraints: ["Left", "Right", "Both"]],
            [name: "When*", type: "ENUM", constraints: ["On", "Off"], description: "Colour shown when the outlet is on or off"],
            [name: "Colour*", type: "ENUM", constraints: ["Red", "Orange", "Yellow", "Green", "Cyan", "Blue", "Purple", "Pink", "White"]],
            [name: "Brightness*", type: "NUMBER", description: "0-100"]
        ]

        fingerprint profileId: "0104", endpointId: "01", inClusters: "0004,0005,EF00,0000,ED00", outClusters: "0019,000A",
                    model: "TS0601", manufacturer: "_TZE284_lq0ffndf", controllerType: "ZGB"
        fingerprint profileId: "0104", endpointId: "01", inClusters: "0004,0005,EF00,0000", outClusters: "0019,000A",
                    model: "TS0601", manufacturer: "_TZE200_lq0ffndf", controllerType: "ZGB"
    }

    preferences {
        input name: "parentFollows", type: "enum", title: "Parent switch follows",
              options: [["left": "Left outlet"], ["right": "Right outlet"],
                        ["either": "Either (on if any outlet is on)"], ["both": "Both (on only if both are on)"]],
              defaultValue: "left", required: true
        input name: "swapOutlets", type: "bool", title: "Swap outlets (use if Left and Right are the wrong way round)",
              defaultValue: false

        input name: "powerOnLeft", type: "enum", title: "Left outlet after a power cut", options: POWER_ON_OPTIONS, defaultValue: "keep"
        input name: "powerOnRight", type: "enum", title: "Right outlet after a power cut", options: POWER_ON_OPTIONS, defaultValue: "keep"
        input name: "childLockSetting", type: "enum", title: "Child lock (disables the touch buttons)",
              options: [["keep": "Leave as set on the device"], ["unlocked": "Unlocked"], ["locked": "Locked"]], defaultValue: "keep"
        input name: "backlightSetting", type: "enum", title: "Backlight",
              options: [["keep": "Leave as set on the device"], ["on": "On"], ["off": "Off"]], defaultValue: "keep"

        input name: "powerDelta", type: "decimal", title: "Report power when it changes by at least (W)", defaultValue: 1.0
        input name: "voltageDelta", type: "decimal", title: "Report voltage when it changes by at least (V)", defaultValue: 1.0
        input name: "currentDelta", type: "decimal", title: "Report current when it changes by at least (A)", defaultValue: 0.01

        input name: "healthInterval", type: "number", title: "Health check interval (minutes, 1-30)",
              defaultValue: 2, range: "1..30"
        input name: "healthMissed", type: "number", title: "Unanswered pings before offline (1-10)",
              defaultValue: 2, range: "1..10"
        input name: "enableInfo", type: "bool", title: "Enable info logging", defaultValue: true
        input name: "enableDebug", type: "bool", title: "Enable debug logging (auto-off after 30 min)", defaultValue: false
    }
}

// ---------------------------------------------------------------------------
// Lifecycle
// ---------------------------------------------------------------------------

void installed() {
    logInfo "Installed"
    sendEvent(name: "healthStatus", value: "unknown")
    configure()
}

void updated() {
    logInfo "Preferences saved"
    unschedule("logsOff")
    if (settings.enableDebug) {
        log.warn "${device.displayName}: debug logging enabled for 30 minutes"
        runIn(1800, "logsOff")
    }
    removeOldSettings()
    // Re-map outlet states in case "Swap outlets" changed
    [1, 2].each { Integer dp -> if (state["dp" + dp]) applyOutletState(dp, state["dp" + dp] as String) }
    scheduleHealthCheck()
    recomputeParentSwitch()
    sendZigbee(settingsCmds())
}

void configure() {
    logInfo "Configuring"
    unschedule()

    state.missed = 0
    state.pingPending = false
    state.remove("confirmFrom")
    state.remove("ledSent")
    removeOldSettings()

    createChildDevices()

    if (!device.currentValue("healthStatus")) sendEvent(name: "healthStatus", value: "unknown")
    pushToChildren([name: "healthStatus", value: device.currentValue("healthStatus") ?: "unknown"])
    if (device.currentValue("energy") == null) sendEnergy()

    List cmds = []
    // Tuya "magic" Basic cluster read: makes TS0601 devices report normally
    cmds += zigbee.readAttribute(0x0000, [0x0004, 0x0000, 0x0001, 0x0005, 0x0007, 0xFFFE], [:], 200)
    cmds << "delay 500"
    cmds += tuyaQuery()
    cmds << "delay 1500"
    cmds += settingsCmds()
    sendZigbee(cmds)

    scheduleHealthCheck()
    if (settings.enableDebug) runIn(1800, "logsOff")
}

void logsOff() {
    device.updateSetting("enableDebug", [value: "false", type: "bool"])
    log.warn "${device.displayName}: debug logging disabled"
}

// ---------------------------------------------------------------------------
// Parsing
// ---------------------------------------------------------------------------

void parse(String description) {
    logDebug "parse: ${description}"
    markAlive()

    Map msg = zigbee.parseDescriptionAsMap(description)
    if (!msg) return

    String cluster = ((msg.cluster ?: msg.clusterId) ?: "").toString().toUpperCase()
    String cmd = (msg.command ?: "").toString().toUpperCase()

    if (cluster == "EF00") {
        List<String> data = (msg.data ?: []).collect { it.toString().toUpperCase() }
        switch (cmd) {
            case "01":      // response to data query
            case "02":      // data report
            case "06":      // status report
                parseTuyaDps(cmd, data)
                break
            case "24":      // time sync request
                sendTimeSync()
                break
            case "0B":      // default response
                if (data.size() >= 2 && data[1] != "00") log.warn "${device.displayName}: Tuya command 0x${data[0]} failed (status 0x${data[1]})"
                break
            case "11":      // MCU version
                logDebug "Tuya MCU version reply: ${data}"
                break
            default:
                logDebug "Unhandled Tuya command ${cmd}: ${data}"
        }
        return
    }

    if (cluster == "0013") {
        logInfo "Device announced (rejoined network)"
        runIn(3, "refresh")
        return
    }

    if (description.startsWith("read attr")) {
        logDebug "Attribute ${cluster}/${msg.attrId} = ${msg.value}"
        return
    }

    logDebug "Unhandled message: cluster ${cluster} cmd ${cmd}"
}

private void parseTuyaDps(String cmd, List<String> data) {
    // data: seq(2) then one or more [dp(1) type(1) len(2) value(len)]
    if (data.size() < 2) return
    String seq = data[0] + data[1]
    Integer i = 2
    while (i + 4 <= data.size()) {
        Integer dp = hexToInt(data[i])
        Integer type = hexToInt(data[i + 1])
        Integer lenHi = hexToInt(data[i + 2])
        Integer lenLo = hexToInt(data[i + 3])
        if (dp == null || type == null || lenHi == null || lenLo == null) {
            logDebug "Malformed Tuya message - rest ignored: ${data}"
            return
        }
        Integer end = i + 4 + lenHi * 256 + lenLo
        if (end > data.size()) {
            logDebug "Tuya message cut off in DP ${dp} - rest ignored: ${data}"
            return
        }
        handleDp(dp, type, data.subList(i + 4, end), cmd, seq)
        i = end
    }
}

private void handleDp(Integer dp, Integer type, List<String> value, String cmd, String seq) {
    Long v = (type == 0x00 || type == 0x03) ? null : bytesToLong(value)
    logDebug "DP ${dp} type ${type} = ${type == 0x00 ? value.join('') : v}"
    // Only DP 107 (backlight colours) is raw bytes; every other DP used here needs a number
    if (dp == 107 ? value.any { hexToInt(it) == null } : v == null) {
        logDebug "DP ${dp} has no usable value - ignored"
        return
    }

    switch (dp) {
        case 1:
        case 2:
            applyOutletState(dp, v ? "on" : "off")
            break
        case 16:
            sendIfChanged("backlight", v ? "on" : "off", "Backlight is ${v ? 'on' : 'off'}")
            break
        case 20:    // energy increment, Wh
            if (v > 0 && isNewEnergy(v, cmd, seq)) {
                state.energyWh = ((state.energyWh ?: 0) as BigDecimal) + v
                logDebug "Energy +${v} Wh (total ${state.energyWh} Wh)"
                sendEnergy()
            }
            break
        case 21:
            sendMeter("amperage", (v as BigDecimal) / 1000, "A", decSetting("currentDelta", 0.01), 3)
            break
        case 22:
            sendMeter("power", (v as BigDecimal) / 10, "W", decSetting("powerDelta", 1.0), 1)
            break
        case 23:
            sendMeter("voltage", (v as BigDecimal) / 10, "V", decSetting("voltageDelta", 1.0), 1)
            break
        case 29:
        case 30:
            Integer side = sideForDp(dp - 28)
            String pob = (["off", "on", "previous"][v as Integer]) ?: "unknown"
            state["pob" + (dp - 28)] = pob
            sendIfChanged(side == 1 ? "powerOnLeft" : "powerOnRight", pob,
                          "${side == 1 ? 'Left' : 'Right'} outlet after a power cut: ${pob}")
            break
        case 101:
            sendIfChanged("childLock", v ? "locked" : "unlocked", "Child lock is ${v ? 'on' : 'off'}")
            break
        case 107:
            state.ledReported = value.join("")
            if (value.size() == 21) {
                [1, 2].each { Integer outletDp ->
                    Integer o = (outletDp == 1) ? 1 : 11
                    def cd = findChild(sideForDp(outletDp))
                    if (cd) cd.parse([
                        [name: "ledOn", value: "${colourName(word(value, o + 1), word(value, o + 3))} ${hexToInt(value[o])}%"],
                        [name: "ledOff", value: "${colourName(word(value, o + 6), word(value, o + 8))} ${hexToInt(value[o + 5])}%"]
                    ])
                }
            }
            sendIfChanged("ledColours", describeLed(value), "Backlight colours: ${describeLed(value)}")
            break
        default:
            logDebug "Unused DP ${dp} = ${type == 0x00 ? value.join('') : v}"
    }
}

// DP 20 is the Wh used since the last report, so counting one report twice inflates the total.
// False for a reply to a data query, and for a repeat of the last report.
private Boolean isNewEnergy(Long wh, String cmd, String seq) {
    String id = device.id.toString()
    Long t = now()

    Long queried = LAST_QUERY[id] as Long
    if (cmd != "02" && queried != null && t - queried < ENERGY_QUERY_MS) {
        logDebug "Energy ${wh} Wh not counted - reply to a data query (command ${cmd}, seq ${seq})"
        return false
    }

    Map last = LAST_ENERGY.put(id, [seq: seq, wh: wh, at: t]) as Map
    if (last && last.seq == seq && last.wh == wh && t - (last.at as Long) < ENERGY_REPEAT_MS) {
        logDebug "Energy ${wh} Wh not counted - repeated report (command ${cmd}, seq ${seq})"
        return false
    }
    logDebug "Energy report: command ${cmd}, seq ${seq}"
    return true
}

private void applyOutletState(Integer dp, String v) {
    if (!(dp in [1, 2])) return
    String prev = state["dp" + dp]
    state["dp" + dp] = v

    Integer side = sideForDp(dp)
    String name = (side == 1) ? "Left" : "Right"
    sendEvent(name: (side == 1 ? "leftSwitch" : "rightSwitch"), value: v, descriptionText: "${name} outlet is ${v}")
    if (prev != v) logInfo "${name} outlet is ${v}"

    def cd = findChild(side)
    if (cd) cd.parse([[name: "switch", value: v, descriptionText: "${cd.displayName} is ${v}"]])

    recomputeParentSwitch()
}

private void recomputeParentSwitch() {
    String l = sideState(1)
    String r = sideState(2)
    String v = null

    switch (settings.parentFollows ?: "left") {
        case "right":
            v = r
            break
        case "either":
            if (l == "on" || r == "on") v = "on"
            else if (l && r) v = "off"
            break
        case "both":
            if (l == "off" || r == "off") v = "off"
            else if (l && r) v = "on"
            break
        default:
            v = l
    }

    if (!v) return
    if (device.currentValue("switch") != v) logInfo "Parent switch is ${v}"
    sendEvent(name: "switch", value: v, descriptionText: "${device.displayName} is ${v}")
}

private String sideState(Integer side) {
    return state["dp" + dpForSide(side)]
}

// ---------------------------------------------------------------------------
// Commands
// ---------------------------------------------------------------------------

void on() {
    sendOnOff(parentTargets(), true)
}

void off() {
    sendOnOff(parentTargets(), false)
}

void childOn(num) {
    Integer side = validOutlet(num)
    if (side) sendOnOff([side], true)
}

void childOff(num) {
    Integer side = validOutlet(num)
    if (side) sendOnOff([side], false)
}

void refresh() {
    logDebug "Refresh"
    sendZigbee(tuyaQuery())
}

void setBacklightColour(String outlet, String when, String colour, level) {
    List<Integer> sides = (outlet == "Both") ? [1, 2] : (outlet == "Right" ? [2] : (outlet == "Left" ? [1] : []))
    if (!sides) {
        log.error "${device.displayName}: invalid outlet '${outlet}' (use Left, Right or Both)"
        return
    }
    Map overrides = [:]
    sides.each { Integer side ->
        def cd = findChild(side)
        if (!cd) {
            log.error "${device.displayName}: backlight colour not set - no child device for the ${side == 1 ? 'Left' : 'Right'} outlet (click Configure to create it)"
            return      // next outlet
        }
        Map led = cd.storeBacklight(when, colour, level)
        if (led) overrides[side] = led
    }
    if (overrides) sendLed(overrides)
}

// Called by a child when its colour settings or its setBacklightColour command change
void componentLedChanged(cd, Map led) {
    Integer side = sideFromChild(cd)
    if (side && led) sendLed([(side): led])
}

void ping() {
    logDebug "Ping"
    sendZigbee(zigbee.readAttribute(0x0000, 0x0001, [:], 0))
}

void resetEnergy() {
    logInfo "Energy reset"
    state.energyWh = 0
    sendEnergy()
}

// Called by children
void componentOn(cd) {
    Integer side = sideFromChild(cd)
    if (side) sendOnOff([side], true)
}

void componentOff(cd) {
    Integer side = sideFromChild(cd)
    if (side) sendOnOff([side], false)
}

void componentRefresh(cd) {
    refresh()
}

Boolean debugEnabled() {
    return settings.enableDebug == true
}

private void sendOnOff(List<Integer> sides, Boolean turnOn) {
    List cmds = []
    sides.each { Integer side ->
        cmds += tuyaDp(dpForSide(side), 0x01, turnOn ? "01" : "00")
        cmds << "delay 300"
    }
    logDebug "Outlet(s) ${sides} -> ${turnOn ? 'on' : 'off'}"
    sendZigbee(cmds)
}

// Commands for the settings that are not "keep"
private List settingsCmds() {
    List cmds = []

    [1: settings.powerOnLeft, 2: settings.powerOnRight].each { Integer side, String val ->
        if (val && val != "keep") {
            Integer dp = 28 + dpForSide(side)
            if (state["pob" + (dp - 28)] != val) {
                cmds += tuyaDp(dp, 0x04, hex2(POWER_ON_VALUES[val] as Integer))
                cmds << "delay 300"
            }
        }
    }

    String lock = settings.childLockSetting
    if (lock && lock != "keep" && device.currentValue("childLock") != lock) {
        cmds += tuyaDp(101, 0x01, lock == "locked" ? "01" : "00")
        cmds << "delay 300"
    }

    String bl = settings.backlightSetting
    if (bl && bl != "keep" && device.currentValue("backlight") != bl) {
        cmds += tuyaDp(16, 0x01, bl == "on" ? "01" : "00")
        cmds << "delay 300"
    }
    return cmds
}

// ---------------------------------------------------------------------------
// Backlight colours (DP 107)
//   byte 0: mode (0 same for both outlets, 1 per outlet) - always sent as 1
//   then per outlet (outlet 1 first, 10 bytes each):
//     on brightness (1), on hue (2, 0-359), on saturation (2, 0-1000),
//     off brightness (1), off hue (2), off saturation (2)
//   Colours come from each outlet's child; "Leave as set on the device" keeps
//   the colour the GPO last reported (or red on / blue off if none reported yet).
// ---------------------------------------------------------------------------

// overrides: side -> backlight settings map from a child that has just changed
private void sendLed(Map overrides) {
    String hex = "01"
    [1, 2].each { Integer outletDp ->
        Integer side = sideForDp(outletDp)
        Map s = (overrides[side] ?: overrides[side as String]) as Map
        if (s == null) {
            try { s = findChild(side)?.backlightSettings() } catch (Exception ignored) { }
        }
        hex += ledBlock(outletDp, s ?: [:])
    }
    logInfo "Setting backlight colours"
    logDebug "DP 107 = ${hex}"
    sendZigbee(tuyaDp(107, 0x00, hex))
}

private String ledBlock(Integer outletDp, Map s) {
    // Current block as reported by the GPO, else defaults
    Integer onLevel = 100, onHue = 0, onSat = 1000, offLevel = 10, offHue = 240, offSat = 1000
    String rep = state.ledReported
    if (rep && rep.length() == 42) {
        List<String> b = (0..<21).collect { Integer i -> rep.substring(i * 2, i * 2 + 2) }
        Integer o = (outletDp == 1) ? 1 : 11
        onLevel = hexToInt(b[o]); onHue = word(b, o + 1); onSat = word(b, o + 3)
        offLevel = hexToInt(b[o + 5]); offHue = word(b, o + 6); offSat = word(b, o + 8)
    }
    if (s.onColour && s.onColour != "keep" && LED_PRESETS[s.onColour]) {
        onHue = LED_PRESETS[s.onColour].hue; onSat = LED_PRESETS[s.onColour].sat
        onLevel = clamp(s.onLevel, 100, 0, 100)
    }
    if (s.offColour && s.offColour != "keep" && LED_PRESETS[s.offColour]) {
        offHue = LED_PRESETS[s.offColour].hue; offSat = LED_PRESETS[s.offColour].sat
        offLevel = clamp(s.offLevel, 10, 0, 100)
    }
    return hex2(onLevel) + hex4(onHue) + hex4(onSat) + hex2(offLevel) + hex4(offHue) + hex4(offSat)
}

private String describeLed(List<String> b) {
    if (b.size() != 21) return "unknown (${b.join('')})"
    String mode = hexToInt(b[0]) == 1 ? "per outlet" : "single"
    List parts = []
    [1, 11].eachWithIndex { Integer o, Integer idx ->
        Integer side = sideForDp(idx + 1)
        String s = (side == 1) ? "Left" : "Right"
        parts << "${s} on ${colourName(word(b, o + 1), word(b, o + 3))} ${hexToInt(b[o])}%, " +
                 "off ${colourName(word(b, o + 6), word(b, o + 8))} ${hexToInt(b[o + 5])}%"
    }
    return "${mode}: " + parts.join("; ")
}

private static Integer word(List<String> b, Integer i) {
    return Integer.parseInt(b[i] + b[i + 1], 16)
}

private static String colourName(Integer hue, Integer sat) {
    if (sat < 200) return "white"
    String match = LED_PRESETS.find { k, v -> v.sat > 0 && v.hue == hue }?.key
    return match ?: "hue ${hue}"
}

// ---------------------------------------------------------------------------
// Tuya helpers
// ---------------------------------------------------------------------------

private List tuyaDp(Integer dp, Integer type, String valueHex) {
    Integer seq = ((((state.seq ?: 0) as Integer) + 1) & 0xFFFF)
    state.seq = seq
    String payload = hex4(seq) + hex2(dp) + hex2(type) + hex4((Integer) (valueHex.length() / 2)) + valueHex
    return zigbee.command(CLUSTER_TUYA, 0x00, payload)
}

// MCU version request, then data query (ask the GPO to send all its readings)
private List tuyaQuery() {
    LAST_QUERY[device.id.toString()] = now()
    List cmds = zigbee.command(CLUSTER_TUYA, 0x10, "0002")
    cmds << "delay 500"
    cmds += zigbee.command(CLUSTER_TUYA, 0x03)
    return cmds
}

private void removeOldSettings() {
    OLD_LED_SETTINGS.each { String n ->
        if (settings.containsKey(n)) {
            try { device.removeSetting(n) } catch (Exception ignored) { }
        }
    }
}

private void sendTimeSync() {
    Long nowMs = now()
    Integer offset = 0
    try { offset = location.timeZone.getOffset(nowMs) } catch (Exception ignored) { }
    String payload = "0008" + zigbee.convertToHexString((int) (nowMs / 1000), 8) +
                     zigbee.convertToHexString((int) ((nowMs + offset) / 1000), 8)
    logDebug "Time sync reply"
    sendZigbee(zigbee.command(CLUSTER_TUYA, 0x24, payload))
}

// ---------------------------------------------------------------------------
// Events
// ---------------------------------------------------------------------------

private void sendMeter(String name, BigDecimal value, String unit, BigDecimal minDelta, Integer scale) {
    BigDecimal v = value.setScale(scale, BigDecimal.ROUND_HALF_UP)
    BigDecimal last = (state["last_" + name] != null) ? new BigDecimal(state["last_" + name].toString()) : null
    if (last != null) {
        Boolean toZero = (v == 0 && last != 0)
        if (!toZero && (v - last).abs() < minDelta) return
    }
    state["last_" + name] = v
    sendEvent(name: name, value: v, unit: unit, descriptionText: "${device.displayName} ${name} is ${v} ${unit}")
}

private void sendEnergy() {
    BigDecimal kwh = (((state.energyWh ?: 0) as BigDecimal) / 1000).setScale(3, BigDecimal.ROUND_HALF_UP)
    sendEvent(name: "energy", value: kwh, unit: "kWh", descriptionText: "${device.displayName} energy is ${kwh} kWh")
}

private void sendIfChanged(String name, String value, String text) {
    if (device.currentValue(name) != value) logInfo text
    sendEvent(name: name, value: value, descriptionText: "${device.displayName}: ${text}")
}

// ---------------------------------------------------------------------------
// Health
// ---------------------------------------------------------------------------

private void scheduleHealthCheck() {
    unschedule("healthCheck")
    Integer n = clamp(settings.healthInterval, 2, 1, 30)
    Integer sec = new Random().nextInt(60)
    schedule("${sec} */${n} * ? * *", "healthCheck")
    logDebug "Health check every ${n} min (offline after ${clamp(settings.healthMissed, 2, 1, 10)} unanswered pings)"
}

void healthCheck() {
    Long lastRx = (state.lastRx ?: 0L) as Long
    Long lastCheck = (state.lastCheck ?: 0L) as Long
    state.lastCheck = now()

    // Any traffic since the last check = alive
    if (lastRx > lastCheck) {
        state.missed = 0
        state.pingPending = false
        return
    }

    // Quiet since the last check. If that check sent a ping, the ping went unanswered.
    if (state.pingPending) {
        Integer limit = clamp(settings.healthMissed, 2, 1, 10)
        Integer missed = (((state.missed ?: 0) as Integer) + 1)
        state.missed = missed
        logDebug "Ping unanswered (${missed}/${limit})"
        if (missed >= limit) {
            // Final confirming ping; offline only if this one goes unanswered too
            state.confirmFrom = now()
            state.pingPending = true
            ping()
            runIn(CONFIRM_SECS, "confirmOffline")
            return
        }
    } else {
        logDebug "No traffic since last check - pinging"
    }

    state.pingPending = true
    ping()
}

void confirmOffline() {
    Long lastRx = (state.lastRx ?: 0L) as Long
    Long from = (state.confirmFrom ?: 0L) as Long
    if (lastRx > from) {
        logDebug "Confirming ping answered - still online"
        return
    }
    setHealth("offline")
}

private void markAlive() {
    state.lastRx = now()
    state.missed = 0
    state.pingPending = false
    if (device.currentValue("healthStatus") != "online") setHealth("online")

    Long lastEvt = (state.lastCheckinEvt ?: 0L) as Long
    if (now() - lastEvt >= 60000L) {
        state.lastCheckinEvt = now()
        String ts = new Date().format("yyyy-MM-dd HH:mm:ss", location.timeZone)
        sendEvent(name: "lastCheckin", value: ts)
        pushToChildren([name: "lastCheckin", value: ts])
    }
}

private void setHealth(String v) {
    String prev = device.currentValue("healthStatus")
    if (prev == v) return
    sendEvent(name: "healthStatus", value: v, descriptionText: "${device.displayName} is ${v}")
    pushToChildren([name: "healthStatus", value: v])
    if (v == "offline") {
        log.warn "${device.displayName} is offline"
    } else {
        logInfo "healthStatus is ${v}"
    }
    if (v == "online" && prev == "offline") runIn(3, "refresh")
}

// ---------------------------------------------------------------------------
// Children
// ---------------------------------------------------------------------------

private void createChildDevices() {
    [1, 2].each { Integer side ->
        if (!findChild(side)) {
            String cdni = childDni(side)
            String label = (side == 1) ? "Left GPO" : "Right GPO"
            addChildDevice("mr_fy_hubitat", "EyZEE Child GPO", cdni, [label: label, isComponent: true])
            logInfo "Created child ${label}"
        }
    }
}

private void pushToChildren(Map evt) {
    getChildDevices().each { cd -> cd.parse([evt]) }
}

private String childDni(Integer side) {
    return "${device.deviceNetworkId}-${side}".toString()
}

// Find an outlet's child by its number (the part after the last "-"), whatever prefix its
// network ID has - children keep their ID when the GPO gets a new Zigbee address or when an
// existing parent device is moved to a new GPO.
private findChild(Integer side) {
    return getChildDevices().find { cd ->
        try { return (cd.deviceNetworkId.tokenize("-").last() as Integer) == side } catch (Exception ignored) { return false }
    }
}

private Integer sideFromChild(cd) {
    try {
        Integer side = cd.deviceNetworkId.tokenize("-").last() as Integer
        if (side in [1, 2]) return side
    } catch (Exception ignored) { }
    log.error "${device.displayName}: cannot determine outlet for child ${cd?.deviceNetworkId}"
    return null
}

// ---------------------------------------------------------------------------
// Helpers
// ---------------------------------------------------------------------------

// side 1 = Left, 2 = Right; outlet DP 1 / 2 unless "Swap outlets" is on
private Integer dpForSide(Integer side) {
    return settings.swapOutlets ? (side == 1 ? 2 : 1) : side
}

private Integer sideForDp(Integer dp) {
    return settings.swapOutlets ? (dp == 1 ? 2 : 1) : dp
}

private List<Integer> parentTargets() {
    switch (settings.parentFollows ?: "left") {
        case "right":  return [2]
        case "either":
        case "both":   return [1, 2]
        default:       return [1]
    }
}

private void sendZigbee(List cmds) {
    List<String> out = (cmds ?: []).collect { it.toString() }
    while (out && out[-1].startsWith("delay")) out.remove(out.size() - 1)
    if (!out) return
    logDebug "Sending: ${out}"
    sendHubCommand(new hubitat.device.HubMultiAction(out, hubitat.device.Protocol.ZIGBEE))
}

private Integer validOutlet(num) {
    Integer side = null
    try { side = num as Integer } catch (Exception ignored) { }
    if (side in [1, 2]) return side
    log.error "${device.displayName}: invalid outlet number '${num}' (use 1 or 2)"
    return null
}

private BigDecimal decSetting(String name, BigDecimal dflt) {
    try {
        if (settings[name] != null) return new BigDecimal(settings[name].toString()).abs()
    } catch (Exception ignored) { }
    return dflt
}

private static Long bytesToLong(List<String> bytes) {
    if (!bytes) return null
    Long v = 0L
    for (String b in bytes) {
        Integer n = hexToInt(b)
        if (n == null) return null
        v = (v << 8) | n
    }
    return v
}

private static String hex2(Integer v) {
    return Integer.toHexString(v & 0xFF).padLeft(2, "0").toUpperCase()
}

private static String hex4(Integer v) {
    return Integer.toHexString(v & 0xFFFF).padLeft(4, "0").toUpperCase()
}

private static Integer hexToInt(Object h) {
    if (h == null) return null
    try {
        return Integer.parseInt(h.toString(), 16)
    } catch (Exception ignored) {
        return null
    }
}

private static Integer clamp(Object v, Integer dflt, Integer lo, Integer hi) {
    Integer n = dflt
    try { if (v != null) n = v as Integer } catch (Exception ignored) { }
    return Math.max(lo, Math.min(hi, n))
}

private void logInfo(String msg) {
    if (settings.enableInfo != false) log.info "${device.displayName}: ${msg}"
}

private void logDebug(String msg) {
    if (settings.enableDebug) log.debug "${device.displayName}: ${msg}"
}
