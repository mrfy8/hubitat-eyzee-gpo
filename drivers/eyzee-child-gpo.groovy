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
 */

metadata {
    definition(name: "EyZEE Child GPO", namespace: "mr_fy_hubitat", author: "mr_fy",
               importUrl: "https://raw.githubusercontent.com/mrfy8/hubitat-eyzee-gpo/main/drivers/eyzee-child-gpo.groovy") {
        capability "Actuator"
        capability "Switch"
        capability "Outlet"
        capability "Refresh"

        attribute "healthStatus", "enum", ["online", "offline", "unknown"]
        attribute "lastCheckin", "string"
    }
}

void installed() {
    logDebug "Installed"
}

void updated() {
    logDebug "Updated"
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

private void logDebug(String msg) {
    Boolean dbg = false
    try { dbg = parent?.debugEnabled() } catch (Exception ignored) { }
    if (dbg) log.debug "${device.displayName}: ${msg}"
}
