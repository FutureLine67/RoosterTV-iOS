"""Export broadcaster name rules from the owned Android TV matcher."""
from pathlib import Path
import json
import re

root = Path(__file__).resolve().parents[1]
source = (root.parent / "AndroidTV/app/src/main/java/com/nuvio/tv/livetv/sports/SportsMatcher.kt").read_text(encoding="utf8")


def rules(name):
    block = source.split("private val " + name + ":", 1)[1].split("\n        )", 1)[0]
    result = {}
    for key, values in re.findall(r'"([^"\n]+)" to listOf\(([^)]+)\)', block):
        result[key] = re.findall(r'"([^"\n]+)"', values)
    if not result:
        raise ValueError("No Android broadcaster rules found: " + name)
    return result


data = {"aliases": rules("NETWORKS"), "excluded": rules("NETWORK_NOT")}
output = root / "tvOS/SportsNetworkRules.swift"
lines = ["// Generated from the owned Android TV SportsMatcher.kt broadcaster rules.", "enum SportsNetworkRules {"]
for key in ["aliases", "excluded"]:
    lines.append("    static let " + key + ": [String: [String]] = [")
    for name, values in data[key].items():
        lines.append("        " + json.dumps(name) + ": [" + ", ".join(json.dumps(v) for v in values) + "],")
    lines.append("    ]")
lines.append("}")
output.write_text("\n".join(lines) + "\n", encoding="utf8")
print(f"Exported {len(data['aliases'])} broadcaster aliases and {len(data['excluded'])} exclusion rules")
