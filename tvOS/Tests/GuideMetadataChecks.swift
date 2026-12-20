import Foundation
#if canImport(FoundationXML)
import FoundationXML
#endif

@main struct GuideMetadataChecks {
    static func main() {
        let now=ISO8601DateFormatter().date(from:"2026-12-20T12:00:00Z")!
        func read(_ xml: String) -> [String:[TVProgramme]] {
            let reader=ProgrammeParser(now:now),parser=XMLParser(data:Data(xml.utf8))
            parser.delegate=reader;precondition(parser.parse());return reader.channels
        }
        let xml="""
        <tv><channel id="station"><icon src="https://example.test/channel.png"/></channel>
        <programme channel="station" start="20261220123000 +0000" stop="20261220133000 +0000">
          <title lang="en">Café &amp; Stories</title><title lang="fr">Second title</title>
          <desc><![CDATA[A programme about cafés & people.]]></desc>
          <category>Drama</category><category>Another category</category>
          <episode-num system="xmltv_ns">1 . 4/20 . </episode-num>
          <icon src="https://user:password@example.test/private.png"/>
          <icon src="https://example.test/programme.png"/>
        </programme>
        <programme channel="station" start="20261220110000 +0000" stop="20261220120000 +0000"><title>Ended</title></programme>
        <programme channel="station" start="20261220140000 +0000" stop="20261220130000 +0000"><title>Reversed</title></programme>
        <programme channel="station" start="20261223120000 +0000" stop="20261223130000 +0000"><title>Outside window</title></programme>
        </tv>
        """
        let rows=read(xml)["station"]!
        precondition(rows.count == 1)
        let show=rows[0]
        precondition(show.title == "Café & Stories" && show.description == "A programme about cafés & people.")
        precondition(show.category == "Drama" && show.episode == "S2E5")
        precondition(show.poster == "https://example.test/programme.png")
        precondition(show.stop.timeIntervalSince(show.start) == 3600)
        let bounded=read("<tv><programme channel=\"s\" start=\"20261220123000\" stop=\"20261220133000\"><title>"+String(repeating:"é",count:700)+"</title><desc>"+String(repeating:"x",count:10000)+"</desc><episode-num system=\"onscreen\">Episode 7</episode-num></programme></tv>")["s"]![0]
        precondition(bounded.title.count == 512 && bounded.description.count == 4096 && bounded.episode == "Episode 7")
        precondition(TVProgramme.episodeLabel(". 0 .",system:"xmltv_ns") == "E1")
        precondition(TVProgramme.episodeLabel("-1 . nope .",system:"xmltv_ns").isEmpty)
        let provider: [String:Any] = ["start_timestamp":now.timeIntervalSince1970,"stop_timestamp":String(now.timeIntervalSince1970+3600),
            "title":Data("Café & Stories".utf8).base64EncodedString(),"description":Data("A detailed description.".utf8).base64EncodedString(),
            "category":"Drama","episode_num":"S2E5","cover":"javascript:alert(1)","icon":"https://example.test/programme.png"]
        let xtream=TVProgramme.xtream(provider,now:now)!
        precondition(xtream.title == show.title && xtream.description == "A detailed description.")
        precondition(xtream.category == show.category && xtream.episode == show.episode && xtream.poster == show.poster)
        var invalid=provider;invalid["stop_timestamp"]=now.timeIntervalSince1970
        precondition(TVProgramme.xtream(invalid,now:now) == nil)
        invalid=provider;invalid["start_timestamp"]=Double.nan
        precondition(TVProgramme.xtream(invalid,now:now) == nil)
        precondition(TVProgramme.image("data:image/png;base64,AA==").isEmpty)
        print("Guide metadata checks passed: XMLTV, Xtream, CDATA, Unicode, episode numbering, artwork validation, text bounds and schedule window.")
    }
}
