import Foundation

func matches(_ networks: [String], _ names: [String]) -> [String] {
    let matcher = SportsNetworkMatcher(networks)
    return names.filter { name in
        guard let prepared = SportsNetworkMatcher.channelName(name) else { return false }
        return matcher.matches(prepared)
    }
}

let espn = ["ESPN", "ESPN+", "ESPN Plus", "ESPN 2", "ESPN U", "ESPN News", "ESPN Deportes"]
precondition(matches(["ESPN+"],espn) == ["ESPN+", "ESPN Plus"])
precondition(matches(["ESPN"],espn) == ["ESPN"])
precondition(matches(["ESPN2"],espn) == ["ESPN 2"])
precondition(matches(["ESPNU"],espn) == ["ESPN U"])
let fox = ["FOX News", "FOX Business", "FOX Weather", "FOX Deportes", "FOX Sports 1", "FOX Sports 2", "KTVI FOX HD"]
precondition(matches(["FOX"],fox) == ["KTVI FOX HD"])
precondition(matches(["FS1"],fox) == ["FOX Sports 1"])
precondition(matches(["FS2"],fox) == ["FOX Sports 2"])
precondition(matches(["CBS"],["KCBS CBS", "CBS News", "CBS Sports Network"]) == ["KCBS CBS"])
precondition(matches(["CBSSN"],["CBS", "CBS Sports Network"]) == ["CBS Sports Network"])
precondition(matches(["FanDuel Sports Network - Detroit"],["FanDuel Detroit HD", "FanDuel Midwest", "Detroit Local"]) == ["FanDuel Detroit HD"])
precondition(matches(["Sky Sports Main Event"],["Sky Sports 1 HD", "Sky Sports Football"]) == ["Sky Sports 1 HD"])
precondition(matches(["NFL Network"],["NFLN HD", "NFL Network Replay", "NFL Network Highlights", "##### NFL Network #####"]) == ["NFLN HD"])
precondition(matches(["NESN"],["NESN HD", "NESNplus"]) == ["NESN HD"])
precondition(matches([],espn).isEmpty)
print("Sports broadcaster aliases, exclusions, plus signs, regional words and banner checks passed")
