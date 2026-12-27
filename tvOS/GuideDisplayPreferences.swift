import Foundation
import CoreFoundation

enum GuideDisplayValue: Equatable {
    case flag(Bool), text(String)
    var wrapped: [String:Any] {
        switch self {
        case .flag(let value): return ["t":"b","v":value]
        case .text(let value): return ["t":"str","v":value]
        }
    }
}

enum GuideDisplayField: String, CaseIterable {
    case info="show_program_details", posters="show_posters", preview="show_preview"
    case episodes="show_episode_numbers", playlist="show_playlist_in_info", small="small_header"
    case clock="clock_24h", hidden="guide_info_hidden", darkness="guide_info_background", backdrop="guide_backdrop"
    var id: String { "live/"+rawValue }
    var defaultSync: Bool { self != .preview }
    var initial: GuideDisplayValue {
        switch self {
        case .small,.clock: return .flag(false)
        case .hidden: return .text("")
        case .darkness: return .text("darker")
        case .backdrop: return .text("auto")
        default: return .flag(true)
        }
    }
    func decode(_ raw: Any?) -> GuideDisplayValue {
        let value=(raw as? [String:Any])?["v"] ?? raw
        switch initial {
        case .flag:
            if let number=value as? NSNumber,CFGetTypeID(number)==CFBooleanGetTypeID() { return .flag(number.boolValue) }
        case .text:
            if let text=value as? String,text.count<=4096 { return .text(text) }
        }
        return initial
    }
}

// Android keeps sharing policy local to each account/device. Values retain the
// Android setup document's raw keys; policy is never added to that document.
struct GuideDisplayPolicy {
    private var root: [String:Any]
    init(data: Data? = nil) {
        if let data,data.count<=512*1024,let decoded=(try? JSONSerialization.jsonObject(with:data)) as? [String:Any],
           decoded["version"] as? Int == 1 { root=decoded } else { root=["version":1] }
    }
    private func keys(_ name: String) -> Set<String> {
        Set((root[name] as? [Any] ?? []).compactMap { $0 as? String }.filter { $0.count<=512 })
    }
    private func own(_ field: GuideDisplayField,_ profile: Int) -> String { field.id+"@"+String(max(1,profile)) }
    func allProfiles(_ field: GuideDisplayField,profile: Int) -> Bool {
        !keys("individual").contains(own(field,profile))
    }
    func explicit(_ field: GuideDisplayField,profile: Int) -> Bool {
        keys("all").contains(field.id) || keys("individual").contains(own(field,profile))
    }
    func slot(_ field: GuideDisplayField,profile: Int) -> String {
        guard explicit(field,profile:profile) else { return field.rawValue }
        return field.rawValue+(allProfiles(field,profile:profile) ? "_all" : "_p"+String(max(1,profile)))
    }
    func canSync(_ field: GuideDisplayField,profile: Int,legacy: Bool? = nil) -> Bool {
        let key=allProfiles(field,profile:profile) ? field.id : own(field,profile)
        let raw=(root["sync"] as? [String:Any])?[key]
        if let number=raw as? NSNumber,CFGetTypeID(number)==CFBooleanGetTypeID() { return number.boolValue }
        return legacy ?? field.defaultSync
    }
    mutating func setSync(_ enabled: Bool,field: GuideDisplayField,profile: Int) {
        var choices=root["sync"] as? [String:Any] ?? [:]
        choices[allProfiles(field,profile:profile) ? field.id : own(field,profile)]=enabled
        root["sync"]=choices
    }
    mutating func setScope(all: Bool,field: GuideDisplayField,profile: Int,legacy: Bool? = nil) {
        let sync=canSync(field,profile:profile,legacy:legacy)
        var common=keys("all"),individual=keys("individual")
        if all { common.insert(field.id);individual.remove(own(field,profile)) }
        else { individual.insert(own(field,profile)) }
        root["all"]=common.sorted();root["individual"]=individual.sorted()
        let key=all ? field.id : own(field,profile)
        if (root["sync"] as? [String:Any])?[key] == nil { setSync(sync,field:field,profile:profile) }
    }
    func encoded() throws -> Data { try JSONSerialization.data(withJSONObject:root,options:.sortedKeys) }
}

enum GuideDisplayPreferences {
    static func value(_ field: GuideDisplayField,profile: Int,policy: GuideDisplayPolicy,
                      server: [String:Any],local: [String:Any],legacy: Bool? = nil) -> GuideDisplayValue {
        let document=policy.canSync(field,profile:profile,legacy:legacy) ? server : local
        return field.decode(document[policy.slot(field,profile:profile)])
    }
    static func patch(_ field: GuideDisplayField,value: GuideDisplayValue,profile: Int,policy: GuideDisplayPolicy,
                      document: [String:Any]) throws -> [String:Any] {
        guard field.decode(value.wrapped) == value else { throw GuideDisplayError.invalidValue }
        var result=document
        let key=policy.slot(field,profile:profile)
        var wrapped=document[key] as? [String:Any] ?? [:]
        for (key,value) in value.wrapped { wrapped[key]=value }
        result[key]=wrapped
        return result
    }
    static func toggledPart(_ part: String,hidden: String) -> String {
        var parts=Set(hidden.split(separator:",").map { String($0).trimmingCharacters(in:.whitespacesAndNewlines) }.filter { !$0.isEmpty })
        if parts.contains(part) { parts.remove(part) } else { parts.insert(part) }
        return parts.sorted().joined(separator:",")
    }
}

enum GuideDisplayError: Error { case invalidValue }

enum GuideDisplayClock {
    static func text(_ date: Date,use24Hour: Bool,timeZone: TimeZone = .current) -> String {
        let formatter=DateFormatter();formatter.locale=Locale(identifier:"en_US_POSIX")
        formatter.timeZone=timeZone;formatter.dateFormat=use24Hour ? "HH:mm" : "h:mm a"
        return formatter.string(from:date)
    }
}

// Android GuideColors opacity levels; the raised surface keeps programme cells legible.
enum GuideDarkness {
    static func surface(_ value: String) -> Double { value == "solid" ? 0.94 : value == "standard" ? 0.50 : 0.66 }
    static func raised(_ value: String) -> Double { value == "solid" ? 0.96 : value == "standard" ? 0.58 : 0.72 }
    static func info(_ value: String) -> Double { value == "solid" ? 0.97 : value == "darker" ? 0.86 : 0.66 }
}
