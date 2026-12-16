/*
 *  EyZEE Child GPO
 *  Child outlet for "EyZEE Zigbee 2 Gang GPO"
 *
 *  https://github.com/mrfy8/hubitat-eyzee-gpo
 *
 *  Based on "Nue Child GPO" v2.0 (mr_fy_hubitat).
 *
 *  2026-12-06  v1.0  - Initial, copied from Nue Child GPO v2.0
 *                    - Removed cleanupStates() (only needed for Nue v1.0 leftovers)
 *  2026-12-06  v1.1  - Backlight colours for this outlet: on / off colour and brightness
 *                      as preferences, and setBacklightColour command (usable from rules)
 *                    - ledOn / ledOff attributes show what the GPO reports
 *  2026-12-17  v1.2  - Brightness settings say they only apply when a colour is chosen
 */

import groovy.transform.Field

@Field static final List COLOUR_OPTIONS = [
    ["keep": "Leave as set on the device"], ["red": "Red"], ["orange": "Orange"], ["yellow": "Yellow"],
    ["green": "Green"], ["cyan": "Cyan"], ["blue": "Blue"], ["purple": "Purple"], ["pink": "Pink"], ["white": "White"]
]

metadata {
    definition(name: "EyZEE Child GPO", namespace: "mr_fy_hubitat", author: "mr_fy",
               importUrl: "https://raw.githubusercontent.com/mrfy8/hubitat-eyzee-gpo/main/drivers/eyzee-child-gpo.groovy") {
        capability "Actuator"
        capability "Switch"
        capability "Outlet"
        capability "Refresh"

        attribute "healthStatus", "enum", ["online", "offline", "unknown"]
        attribute "lastCheckin", "string"
        attribute "ledOn", "string"
        attribute "ledOff", "string"

        command "setBacklightColour", [
            [name: "When*", type: "ENUM", constraints: ["On", "Off"], description: "Colour shown when the outlet is on or off"],
            [name: "Colour*", type: "ENUM", constraints: ["Red", "Orange", "Yellow", "Green", "Cyan", "Blue", "Purple", "Pink", "White"]],
            [name: "Brightness*", type: "NUMBER", description: "0-100"]
        ]
    }

    preferences {
        input name: "ledOnColour", type: "enum", title: "Backlight colour when on", options: COLOUR_OPTIONS, defaultValue: "keep"
        input name: "ledOnLevel", type: "number", title: "Backlight brightness when on (0-100) - only used when a colour is chosen above", range: "0..100", defaultValue: 100
        input name: "ledOffColour", type: "enum", title: "Backlight colour when off", options: COLOUR_OPTIONS, defaultValue: "keep"
        input name: "ledOffLevel", type: "number", title: "Backlight brightness when off (0-100) - only used when a colour is chosen above", range: "0..100", defaultValue: 10
    }
}

void installed() {
    logDebug "Installed"
}

void updated() {
    logDebug "Updated"
    Map led = backlightSettings()
    if (led.onColour != "keep" || led.offColour != "keep") parent?.componentLedChanged(device, led)
}

// Children receive no raw Zigbee traffic; the parent forwards events.
void parse(String description) {
    logDebug "Unexpected raw parse: ${description}"
}

void parse(List events) {
    events?.each { Map evt ->
        logDebug "Event: ${evt}"
        sendEvent(evt)
    }
}

void on() {
    parent?.componentOn(device)
}

void off() {
    parent?.componentOff(device)
}

void refresh() {
    parent?.componentRefresh(device)
}

void setBacklightColour(String when, String colour, level) {
    Map led = storeBacklight(when, colour, level)
    if (led) parent?.componentLedChanged(device, led)
}

// Called by the parent for its Left / Right / Both command: store only, the parent sends once.
// Returns this outlet's full backlight settings including the change (null if invalid).
Map storeBacklight(String when, String colour, level) {
    String w = (when ?: "").toLowerCase()
    String c = (colour ?: "").toLowerCase()
    if (!(w in ["on", "off"]) || !(c in ["red", "orange", "yellow", "green", "cyan", "blue", "purple", "pink", "white"])) {
        log.error "${device.displayName}: invalid backlight colour '${when}' / '${colour}'"
        return null
    }
    Integer lv = 0
    try { lv = Math.max(0, Math.min(100, level as Integer)) } catch (Exception ignored) { lv = (w == "on") ? 100 : 10 }
    String key = (w == "on") ? "ledOn" : "ledOff"
    device.updateSetting("${key}Colour", [value: c, type: "enum"])
    device.updateSetting("${key}Level", [value: lv, type: "number"])
    logDebug "Backlight when ${w}: ${c} ${lv}%"
    Map led = backlightSettings()
    led[w + "Colour"] = c
    led[w + "Level"] = lv
    return led
}

// Read by the parent when it builds the GPO's colour packet
Map backlightSettings() {
    return [onColour : settings.ledOnColour ?: "keep", onLevel: settings.ledOnLevel,
            offColour: settings.ledOffColour ?: "keep", offLevel: settings.ledOffLevel]
}

private void logDebug(String msg) {
    Boolean dbg = false
    try { dbg = parent?.debugEnabled() } catch (Exception ignored) { }
    if (dbg) log.debug "${device.displayName}: ${msg}"
}
