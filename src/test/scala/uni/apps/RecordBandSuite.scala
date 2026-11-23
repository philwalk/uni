package uni.apps

import munit.FunSuite
import uni.*
import uni.data.*

/** THE RECORD BANDS (`recordbands-2026-09-26.tsv`): the shipped `RecordBand` literals and the
  * typical-year and up-day-share anchors are re-derived from the fixture; a banded row's percentile
  * never contradicts its miss; and a pinned series fixes `seriesReadings` and `recordResamples` to
  * the bit, so the Rust twin's `record_band_tests`, which pins the same values, shows the twins read
  * a record identically. */
class RecordBandSuite extends FunSuite:
  private def fixtureLines(name: String): Vector[String] =
    Paths.get(s"test-data/equity-anchors/$name").lines.toVector
      .filterNot(l => l.startsWith("#") || l.trim.isEmpty)
  /** the record-band fixture's rows, then the conditional rate rows' (`rateafter-2026-09-30.tsv`,
    * the same columns) without their header */
  private lazy val lines: Vector[String] =
    fixtureLines("recordbands-2026-11-22.tsv") ++ fixtureLines("rateafter-2026-09-30.tsv").drop(1) ++
      fixtureLines("volexit-2026-10-20.tsv").drop(1) ++ fixtureLines("volstate-2026-10-20.tsv").drop(1) ++
      fixtureLines("bond10-2026-10-05.tsv").drop(1) ++ fixtureLines("tips-2026-11-07.tsv").drop(1) ++
      fixtureLines("stockbond-2026-10-18.tsv").drop(1)

  private def row(set: String, name: String): Vector[Double] =
    lines.map(_.split('\t').toVector).find(r => r(0) == set && r(1) == name)
      .getOrElse(fail(s"fixture row [$set $name] missing")).drop(6).map(_.toDouble)

  private val sets = Vector(("sp500", MarketSim.SP500Anchors), ("nasdaq", MarketSim.NasdaqAnchors))

  /** The series both twins pin: uniform draws, no transcendental, with a 6% fall every 97
    * sessions so it has episodes to count. */
  private def pinnedSeries: Array[Double] =
    val rng = new NumPyRNG(20260918L)
    Array.tabulate(3000) { i =>
      val u = rng.nextDouble()
      if i % 97 == 50 then -0.06 else (u - 0.48) * 0.03
    }

  // A LEVEL GATE on a record-banded quantity admits every reading the record's own 5th-95th does:
  // a gate narrower than what the record's history produces fails worlds the record cannot tell
  // from itself.  Return per vol is left out on purpose: its gate is a population value, and a band
  // drawn from the record's blocks would readmit its luckiest decades.
  test("a level gate is never narrower than its record's own spread") {
    for (set, a) <- sets; (name, gate) <- Vector(("equity vol %", a.volBand), ("typical-year vol %", a.yearVolBand)) do
      val b = a.recordBands.find(_.name == name).getOrElse(fail(s"$set carries no $name band"))
      val (p5, p95) = b.spread
      assert(gate._1 <= p5 && gate._2 >= p95, s"$set $name: gate $gate inside the record's $p5-$p95")
  }

  test("the shipped bands are the fixture's rows") {
    val header = lines.head.split('\t').toVector
    assertEquals(header.slice(7, 30), MarketSim.RecordBandPcts.map(p => s"p$p"),
      "the fixture carries the shipped grid")
    assertEquals(header.drop(30), Vector("jointC", "jointLo", "jointHi"), "and the joint band")
    for (set, a) <- sets do
      assertEquals(a.recordBands.map(_.name),
        MarketSim.RecordBandRows ++ MarketSim.RateBandRows ++ MarketSim.BondBandRows ++ MarketSim.RateAfterRows ++
          MarketSim.VolExitRows ++ MarketSim.Bond10BandRows ++ MarketSim.CpiBandRows ++ MarketSim.CpiEraRows ++
          MarketSim.RealYieldBandRows ++ MarketSim.BreakevenBandRows ++ MarketSim.TipsBandRows ++ MarketSim.RealRateBandRows ++
          MarketSim.StockBondBandRows ++ Vector(MarketSim.CpiNewsRow) ++ MarketSim.BondStressRows ++ MarketSim.RateStayRows,
        s"$set: the literals follow RecordBandRows, RateBandRows, BondBandRows, RateAfterRows, VolExitRows, Bond10BandRows, CpiBandRows, CpiEraRows, RealYieldBandRows, BreakevenBandRows, TipsBandRows, RealRateBandRows, StockBondBandRows, CpiNewsRow, BondStressRows, RateStayRows")
      for b <- a.recordBands do
        val r = row(set, b.name)
        assertEquals(b.record, r.head, s"$set ${b.name}: record")
        assertEquals(b.q, r.slice(1, 24), s"$set ${b.name}: percentiles")
        assertEquals((b.jointC, b.joint), (r(24), (r(25), r(26))), s"$set ${b.name}: joint band")
  }

  test("the typical-year and up-day anchors are the fixture's records") {
    for (set, a) <- sets do
      val ty = row(set, "typical-year vol %").head
      assertEqualsDouble(a.yearVol, ty, 0.1, s"$set: typical year against the record's phase mean")
      val up = row(set, "up-day share %").head
      assertEqualsDouble(a.upShare, up, 0.1, s"$set: up-day share against the record's")
      val vt = row(set, "vol-timing edge pts/yr").head
      assertEqualsDouble(a.volTiming, vt, 1e-6, s"$set: vol-timing edge against the record's")
      if set == "nasdaq" then
        // the Nasdaq's downside loss target follows its graded record, the long tech record, as
        // the vol-timing edge's does; the S&P's stays the asymmetry fixture's
        val dv = row(set, "downside vol excess %").head
        assertEqualsDouble(a.semiExcess, dv, 1e-6, s"$set: downside vol excess against the record's")
  }

  // THE VOLATILITY STATE's rows are one family on their own window (item 62): the Nasdaq's the
  // long tech record at 72 years, not its 27-year equity window, the S&P's its equity window; the
  // Nasdaq's reference readings are the QQQ window's records as the fixture reads them.
  // THE RECENT ERA's rows are one group on their own window (2026-11-05): the S&P's CRSP 2009-2024
  // at 16 years, not its 72-year equity window; the Nasdaq's its equity window.
  test("the recent rows read their own window") {
    val sp = MarketSim.SP500Anchors
    assertEquals(sp.recentYears, 16)
    assertNotEquals(sp.recentYears, sp.equityYears)
    assertEquals(sp.recentRows, MarketSim.Sp500RecentRows)
    for n <- MarketSim.Sp500RecentRows do
      assertEquals(MarketSim.recordBandYears(sp, n), sp.recentYears, s"[$n]")
    assert(MarketSim.anchorGroups(sp).exists((w, y, ns) =>
        w == sp.recentWindow && y == sp.recentYears && ns == MarketSim.Sp500RecentRows),
      "the rows are one anchor group on their own window")
    val nq = MarketSim.NasdaqAnchors
    assertEquals((nq.recentWindow, nq.recentYears), (nq.equityWindow, nq.equityYears))
    assertEquals(nq.recentRows, MarketSim.RecentRows)
  }

  // THE WHOLE SHORT RUNGS are one group on their own window: the S&P's CRSP 1999-03-11..2026-06-30 at
  // 27 years, not its 72-year equity window; the Nasdaq's ordinary-time rungs its equity window.
  test("the short rungs read their own window") {
    val sp = MarketSim.SP500Anchors
    assertEquals(sp.equityVrYears, 27)
    assertNotEquals(sp.equityVrYears, sp.equityYears)
    assertEquals(sp.equityVrRows, MarketSim.WholeShortRungs)
    for n <- MarketSim.WholeShortRungs do
      assertEquals(MarketSim.recordBandYears(sp, n), sp.equityVrYears, s"[$n] on the sessions after the cut")
    assert(MarketSim.anchorGroups(sp).exists((w, y, ns) =>
        w == sp.equityVrWindow && y == sp.equityVrYears && ns == MarketSim.WholeShortRungs),
      "the whole rungs are one anchor group on their own window")
    val nq = MarketSim.NasdaqAnchors
    assertEquals((nq.equityVrWindow, nq.equityVrYears), (nq.equityWindow, nq.equityYears))
    assertEquals(nq.equityVrRows, MarketSim.OutsideDeclinesRungs)
  }

  test("the S&P reports the long record read of the whole short rungs") {
    // graded on the sessions after the cut, the three rungs keep their 1954-2026 read beside it,
    // never graded: the records of the fixture that graded them on that window
    val sp   = MarketSim.SP500Anchors
    val long = sp.reported.filter(_.family == MarketSim.RowFamily.WholeRungs)
    assertEquals(long.size, 1)
    val r = long.head
    assertEquals((r.window, r.years), (sp.equityWindow, sp.equityYears))
    assertEquals(r.start, MarketSim.WindowStart.Last)
    assertEquals(MarketSim.RowFamily.WholeRungs.rows, MarketSim.WholeShortRungs)
    val before = fixtureLines("recordbands-2026-11-08.tsv").map(_.split('\t').toVector)
    for (n, k) <- MarketSim.WholeShortRungs.zipWithIndex do
      val f = before.find(x => x(0) == "sp500" && x(1) == n).getOrElse(fail(s"fixture row [sp500 $n] missing"))
      assertEquals(f(3), "1954-01-05..2026-06-30", s"[$n]")
      assertEquals(r.records(k), f(6).toDouble, s"[$n]")
      assertNotEquals(r.records(k), row("sp500", n)(0), s"[$n] graded on its own window")
    assert(MarketSim.NasdaqAnchors.reported.forall(_.family != MarketSim.RowFamily.WholeRungs),
      "the Nasdaq grades its rungs on one window")
  }

  test("the S&P reports the century read of the recent rows") {
    // graded on the recent era, the four rows keep their whole-record read beside it, never graded
    val sp      = MarketSim.SP500Anchors
    val century = sp.reported.filter(_.family == MarketSim.RowFamily.Recent)
    assertEquals(century.size, 1)
    val r = century.head
    assertEquals(r.years, sp.equityYears)
    assertEquals(r.window, sp.equityWindow)
    assertEquals(r.start, MarketSim.WindowStart.Last)
    assertEquals(r.records.size, MarketSim.Sp500RecentRows.size)
    assertEquals(MarketSim.RowFamily.Recent.rows, MarketSim.Sp500RecentRows)
    assert(r.records(0) < sp.vol, "the century's vol sits below the recent era's")
    for (k, q) <- Vector((1, 20), (2, 60), (3, 120)) do
      val b = sp.recordBands.find(_.name == s"variance ratio ${q}d outside declines").getOrElse(fail("a recent-era band"))
      assert(!r.records(k).isNaN && !b.record.isNaN, s"variance ratio ${q}d outside declines")
    assert(MarketSim.NasdaqAnchors.reported.forall(_.family != MarketSim.RowFamily.Recent),
      "the Nasdaq grades the rows on the recent era already")
  }

  test("the vol state rows read their own window and the reference is the QQQ window's") {
    val a = MarketSim.NasdaqAnchors
    assertEquals(a.volStateYears, 72)
    assertNotEquals(a.volStateYears, a.equityYears)
    for n <- MarketSim.VolStateRows do
      assertEquals(MarketSim.recordBandYears(a, n), a.volStateYears, s"[$n]")
    assert(MarketSim.anchorGroups(a).exists((w, y, ns) =>
        w == a.volStateWindow && y == a.volStateYears && ns == MarketSim.VolStateRows),
      "the family is one anchor group on its own window")
    val sp = MarketSim.SP500Anchors
    assertEquals((sp.volStateWindow, sp.volStateYears), (sp.equityWindow, sp.equityYears))
    assert(sp.volStateReference.isEmpty)
    val rec = a.volStateReference.getOrElse(fail("the Nasdaq reports QQQ's own window"))
    assertEquals(rec, MarketSim.VolStateQqqRecord)
    // the reference is the fixture's reading of the QQQ window alone, under the reference rows' names
    for (name, k) <- MarketSim.VolStateReferenceRows.zipWithIndex do
      assertEquals(row("nasdaq", name).head, rec(k), s"[$name]")
    // the same window is placed among the world's 27-year histories, at the end and from the
    // conditioned starts, each from the one record
    val placed = a.reported.filter(_.family == MarketSim.RowFamily.VolState)
    placed.foreach(r => assertEquals((r.window, r.years, r.records), ("QQQ 1999-2026", 27, rec)))
    assertEquals(placed.map(_.start),
                 Vector(MarketSim.WindowStart.Last, MarketSim.WindowStart.GapTop(10), MarketSim.WindowStart.GapTop(3),
                        MarketSim.WindowStart.GapTop(1)))
  }

  // The first-passage cut opens where the path's valuation gap first reaches the threshold with the
  // window left, runs the window's sessions beside the price, and is absent where the path never
  // gets there in time; the threshold leaves the asked share of sessions at or above it.
  test("the gap's first passage opens where the gap first reaches the top") {
    val main = MarketSim.simPaths(MarketSim.Defaults, 8, 12, MarketSim.DefaultSeed)
    def gap(p: MarketSim.Path, i: Int): Double = MarketSim.lnDet(p.price(i) / p.fundamental(i))
    for pct <- Vector(50, 10, 1) do
      val q = MarketSim.gapThreshold(main, pct)
      val all = main.flatMap(p => p.price.indices.map(gap(p, _)))
      val above = all.count(_ >= q)
      val want = (all.length * pct + 99) / 100
      assert(above >= want && above < want + 8, s"top $pct%: $above vs $want")
      val n = 5 * MarketSim.DaysPerYear
      for p <- main do
        val first = (0 to p.price.length - n).find(i => gap(p, i) >= q)
        (first, MarketSim.gapFirstPassage(p, 5, q)) match
          case (None, None) => ()
          case (Some(s), Some(win)) =>
            assert(win.price.sameElements(p.price.slice(s, s + n)))
            assert(win.rate.sameElements(p.rate.slice(s, s + n)))
            assertEquals(win.traded.length, math.min(p.traded.length, n))
            assert(win.sat.isEmpty && win.macroPanel.isEmpty)
            assert((0 until s).forall(i => gap(p, i) < q))
          case (a, b) => fail(s"top $pct%: $a against ${b.isDefined}")
      assert(MarketSim.gapFirstPassage(main(0), 13, q).isEmpty)
  }

  test("the vol state reader and resampler are the rows' own") {
    // the family's reader is the five rows' own functions, and its resampler takes the blocks the
    // exit's and the record bands' resamplers take
    def bits(x: Double): Long = java.lang.Double.doubleToRawLongBits(x)
    val r     = pinnedSeries
    val exits = r.toVector.map(x => MarketSim.VolExitDay(x, x, 0.02, 1.0))
    val days  = r.toVector.zip(exits).map((x, e) => MarketSim.VolStateDay(x, e))
    val exit3 = MarketSim.volExitOf(exits)
    val want  = Vector(MarketSim.semiExcessOf(r), MarketSim.volTimingOf(r)) ++ exit3
    assertEquals(MarketSim.volStateOf(days).map(bits), want.map(bits))
    val ours  = MarketSim.volStateResamples(days, 5, 20260918L)
    val exit  = MarketSim.volExitResamples(exits, 5, 20260918L)
    val bands = MarketSim.recordResamples(r, 5, 20260918L)
    for k <- 0 until 5 do
      for j <- 0 until 3 do assertEquals(bits(ours(k)(j + 2)), bits(exit(k)(j)), s"resample $k")
      assertEquals(bits(ours(k)(0)), bits(bands(k)(7)), s"resample $k")
      assertEquals(bits(ours(k)(1)), bits(bands(k)(12)), s"resample $k")
  }

  /** Thirty years of `pinnedSeries`' draws, for the rows a year is one observation of. */
  private def pinnedLongSeries: Array[Double] =
    val rng = new NumPyRNG(20260929L)
    Array.tabulate(7560): i =>
      val u = rng.nextDouble()
      if i % 97 == 50 then -0.06 else (u - 0.47) * 0.03

  // THE MULTI-YEAR ROWS' anchors are `multiyear-2026-09-29.tsv`'s records, row for row in both
  // windows, and each statistic reads a hand-built series as stated.
  // THE SECTOR ROWS read a hand-built panel as stated, and the fixture holds the record's 12-1
  // momentum on 10 industries as the docs quote it.
  test("the sector rows read a hand panel as stated and the fixture is the record") {
    val months = 40
    def ind(x: Double) = Vector.fill(months)(Some(x): Option[Double])
    val p = MarketSim.SectorPanel(Vector(ind(0.02), ind(0.0), ind(-0.02)), Vector.fill(months)(0.0), Vector.fill(months)(0.0))
    val m = MarketSim.sectorMomentum(p, 11, 1, 0)
    assertEquals(m.spreads.length, months - 12)
    assert(math.abs(m.mean - 0.04) < 1e-12 && m.sharePositive == 1.0)
    val (lo, hi) = MarketSim.sectorMomentumBand(m.spreads, 50, 7L)
    assert(math.abs(lo - 0.04) < 1e-12 && math.abs(hi - 0.04) < 1e-12)
    val d = Vector.tabulate(months)(k => Some(if (k / 12) % 2 == 0 then 0.01 else -0.01): Option[Double])
    val (v, n) = MarketSim.sectorTrend(MarketSim.SectorPanel(Vector(d), Vector.fill(months)(0.0), Vector.fill(months)(0.0)),
                                       MarketSim.SectorTrend.Sign12, 0)
    assertEquals(n, months - 12)
    assert(!v.isNaN)
    // constant industries have no correlation to read, and a NaN there is the honest answer
    val (s, ns) = MarketSim.sectorShape(p)
    assert(s(0) > 0.0 && s(1).isNaN)
    assertEquals(ns(0), months)
    val row = Paths.get("test-data/equity-anchors/sectors-2026-09-30.tsv").lines
      .find(_.startsWith("momentum\tindustries10\t12-1\tall\tmean spread")).getOrElse(fail("the 12-1 row"))
    assertEquals(row.split("\t")(5), "0.003923")
  }

  // THE LONG SECTOR ROWS read a hand-built panel as stated: industries in one order month after
  // month correlate at 1 over either look-back, flows in the returns' order at 1 and against it
  // at -1, a year with a month's flow missing is left out, an industry with a blank month is
  // left out, and a panel without flows reads no flow row.
  test("the long sector rows read a hand panel as stated") {
    val months = 264
    def ind(x: Double) = Vector.fill(months)(Some(x): Option[Double])
    def panel(flows: Vector[Vector[Option[Double]]]) =
      MarketSim.SectorPanel(Vector(ind(0.01), ind(0.0), ind(-0.01)), Vector.fill(months)(0.0), Vector.fill(months)(0.0), flows)
    val (v0, n0) = MarketSim.sectorLongRows(panel(Vector.empty))
    assert(math.abs(v0(0) - 1.0) < 1e-12 && math.abs(v0(1) - 1.0) < 1e-12)
    assertEquals(n0, Vector(144, 144, 13, 0, 0, 0))
    val (up, down) = (120.0 * math.log(1.01), 120.0 * math.log(0.99))
    val m = (up + down) / 3.0
    val sd = math.sqrt(((up - m) * (up - m) + m * m + (down - m) * (down - m)) / 3.0)
    assert(math.abs(v0(2) - sd) < 1e-12, s"${v0(2)} against $sd")
    assert(v0.drop(3).forall(_.isNaN))
    val (v1, n1) = MarketSim.sectorLongRows(panel(Vector(ind(0.03), ind(0.02), ind(0.01))))
    assert(v1.drop(3).forall(x => math.abs(x - 1.0) < 1e-12), v1.toString)
    assertEquals(n1.drop(3), Vector(21, 21, 19))
    val against = Vector(ind(0.01).updated(5, None), ind(0.02), ind(0.03))
    val q0 = panel(against)
    val q = q0.copy(returns = q0.returns :+ ind(0.05).updated(7, None), flows = q0.flows :+ ind(0.09))
    val (v2, n2) = MarketSim.sectorLongRows(q)
    assert(math.abs(v2(3) - 1.0) < 1e-12 && math.abs(v2(4) + 1.0) < 1e-12 && math.abs(v2(5) + 1.0) < 1e-12)
    assertEquals(n2, Vector(144, 144, 13, 20, 21, 18))
    val rows = MarketSim.sectorRowsOfPanel(q)
    def bits(x: Double): Long = java.lang.Double.doubleToRawLongBits(x)
    assertEquals(bits(rows(7)), bits(v2(0)))
    assertEquals(bits(rows(12)), bits(v2(5)))
  }

  test("the profit decline anchors are the fixture's records and the reader reads as stated") {
    val rows = Paths.get("test-data/equity-anchors/profits-2026-10-19.tsv").lines.toVector
      .filterNot(l => l.startsWith("#") || l.trim.isEmpty || l.startsWith("set\t"))
      .map(_.split('\t').toVector)
    assertEquals(rows.length, 10, "two sets, five rows, one ruler")
    for (set, a) <- Vector(("sp500", MarketSim.SP500Anchors), ("nasdaq", MarketSim.NasdaqAnchors))
        (name, got) <- MarketSim.ProfitDeclineRows.zip(a.profitDecline) do
      val rec = rows.find(f => f(0) == set && f(1) == name).getOrElse(fail(s"fixture row [$set] $name missing"))
      assertEqualsDouble(got, rec(5).toDouble, 1e-6, s"$set: $name against the record's")
      assert(a.profitWindow.endsWith(rec(3)), s"$set: the window ${rec(3)}")
      assertEquals(a.profitYears, rec(4).toInt / MarketSim.QuartersPerYear, s"$set: the horizon")
    // a hand series, five years of quarters: flat, a fall of 20% over two quarters, regained in
    // three, flat again; one decline, 20 a century
    val lv = Array.fill(8)(100.0) ++ Array(90.0, 80.0, 85.0, 95.0, 100.0) ++ Array.fill(7)(100.0)
    val r = MarketSim.profitDeclineOf(lv)
    assertEqualsDouble(r(0), 20.0, 1e-12); assertEqualsDouble(r(1), 20.0, 1e-9)
    assertEqualsDouble(r(2), 20.0, 1e-9); assertEqualsDouble(r(3), 6.0, 1e-12); assertEqualsDouble(r(4), 9.0, 1e-12)
    // a fall under the depth is no episode; a series that never regains reads its regain as NaN
    assert(MarketSim.profitEpisodes(Array(100.0, 95.0, 100.0)).isEmpty)
    val open = MarketSim.profitDeclineOf(Array.fill(4)(100.0) ++ Array.fill(4)(80.0))
    assertEqualsDouble(open(0), 50.0, 1e-12); assert(open(4).isNaN)
  }

  test("the multi-year anchors are the fixture's records and the statistics read as stated") {
    val rows = Paths.get("test-data/equity-anchors/multiyear-2026-09-29.tsv").lines.toVector
      .filterNot(l => l.startsWith("#") || l.trim.isEmpty || l.startsWith("set\t"))
      .map(_.split('\t').toVector)
    assertEquals(rows.length, 40, "two sets, two windows, eight rows, and the Nasdaq's splice")
    def record(set: String, name: String, series: String): Double =
      rows.find(f => f(0) == set && f(1) == name && f(2) == series)
        .getOrElse(fail(s"fixture row [$set] $name $series missing"))(5).toDouble
    val graded = Vector(("sp500", MarketSim.SP500Anchors, "CRSP", "CRSP"),
                        ("nasdaq", MarketSim.NasdaqAnchors, "QQQ", "IXIC+NDX"))
    for (set, a, series, longSeries) <- graded do
      val windows = a.multiYear.map(m => (MarketSim.MultiYearRows, m, series)).toVector :+
        (MarketSim.MultiYearLongRows, a.multiYearLong, longSeries)
      for (names, records, s) <- windows; (name, got) <- names.zip(records) do
        assertEqualsDouble(got, record(set, name, s), 1e-6, s"$set: $name against the record's")
    assert(MarketSim.NasdaqAnchors.multiYear.isEmpty, "the Nasdaq's QQQ window is reported, not graded")
    // the reported windows: QQQ under the equity window's names, the NDX under the long's
    for rec <- MarketSim.NasdaqAnchors.reported.filter(_.family == MarketSim.RowFamily.MultiYear) do
      val (series, names) =
        if rec.window.startsWith("QQQ") then ("QQQ", MarketSim.MultiYearRows) else ("NDX", MarketSim.MultiYearLongRows)
      for (name, got) <- names.zip(rec.records) do
        assertEqualsDouble(got, record("nasdaq", name, series), 1e-6, s"nasdaq reported $series: $name")
    // forty years that alternate +20% and -10%, each year's move made in its first session so a
    // block at any phase holds whole moves: successive years are perfectly opposed, and three of
    // them vary no more than one
    val y = MarketSim.DaysPerYear
    val alt = Array.tabulate(40 * y): i =>
      if i % y != 0 then 0.0 else if (i / y) % 2 == 0 then 0.2 else -0.1
    val m = MarketSim.multiYearReadings(alt)
    assertEqualsDouble(m(0), -1.0, 1e-9, "annual autocorr")
    assert(m(1) > 0.30 && m(1) < 0.37, s"variance ratio 3y ${m(1)}")
    // a constant return: every 3-year window is the mean one, and nothing falls
    val flat = MarketSim.multiYearReadings(Array.fill(10 * y)(0.0004))
    assertEqualsDouble(flat(3), 0.0, 1e-9, "3y p95 excess")
    assert(flat(4).isNaN, "no decline, no gap")
    assert(flat(5).isNaN && flat(6).isNaN, "no decline, no length")
    assertEqualsDouble(flat(7), 0.0, 1e-12, "never under water")
    assert(MarketSim.multiYearReadings(Array.fill(5 * y)(0.0004))(3).isNaN, "under six years, no 3-year tail")
    // three falls of 0.4 log, their peaks ten years and five years apart and the fall's own
    // session, each climbed out of at 0.001 a session: 177 sessions more than 20% under the peak
    // after the first two, and the last 101 sessions after the third
    val r = Array.fill(5 * y)(0.001) ++ Array(-0.4) ++ Array.fill(10 * y)(0.001) ++ Array(-0.4) ++
      Array.fill(5 * y)(0.001) ++ Array(-0.4) ++ Array.fill(100)(0.001)
    val f = MarketSim.multiYearReadings(r)
    assertEqualsDouble(f(4), (10 * y + 1).toDouble / y, 1e-9, "decline gap p90")
    assertEqualsDouble(f(7), (177 + 177 + 101) * 100.0 / (r.length + 1), 1e-9, "under water")
    // each fall takes one session; the third is never regained and does not count
    val one = 1.0 / y
    assertEqualsDouble(f(5), one, 1e-12, "length p50")
    assertEqualsDouble(f(6), one, 1e-12, "length max")
    // a fall spread over 300 sessions, regained: its length is the fall's
    val slow = Array.fill(3 * y)(0.001) ++ Array.fill(300)(-0.001) ++ Array.fill(3 * y)(0.001)
    val sl = MarketSim.multiYearReadings(slow)
    assertEqualsDouble(sl(5), 300.0 / y, 1e-12, "slow fall")
    assertEquals(sl(5), sl(6))
  }

  // THE JOINT BAND holds the histories it is read from: on every row of a window at once, all but
  // about `MultiYearAlpha / 2` of them; and a window is read at its own length.
  test("the multi-year band holds the histories it is read from") {
    val rng = new NumPyRNG(20260929L)
    val reads = Vector.fill(1000)(Vector.fill(8)(rng.randn()))
    val bands = MarketSim.multiYearBands(Vector((MarketSim.MultiYearRows, reads)))
    val inside = reads.count: x =>
      MarketSim.MultiYearRows.zip(x).forall: (n, v) =>
        val (lo, hi) = bands(n)
        v >= lo && v <= hi
    assert(inside >= 940 && inside <= 960, s"$inside of 1000 histories inside every band")
    assert(MarketSim.multiYearBands(Vector((MarketSim.MultiYearRows, reads.take(10)))).isEmpty,
      "too few histories to place a record")
    for a <- Vector(MarketSim.SP500Anchors, MarketSim.NasdaqAnchors) do
      val sims = MarketSim.simPaths(MarketSim.Defaults, 2, a.bubbleYears, MarketSim.DefaultSeed)
      val long = MarketSim.multiYearHistories(a, sims, a.bubbleYears)
      assertEquals(long.map(_._1), Vector(MarketSim.MultiYearLongRows), s"${a.name}: one window at the long horizon")
      assert(MarketSim.multiYearHistories(a, sims, 3).isEmpty)
  }

  test("a pinned series reads the same multi-year rows in both twins") {
    // `record_band_tests` pins these same values; a change here is a change there
    val r = pinnedLongSeries
    assertEquals(MarketSim.multiYearReadings(r), Vector(
      -0.027652854715084944, 1.0932546095255011, 1.3537020801900945, 0.48959164694365975,
      9.384920634920634, 0.873015873015873, 1.996031746031746, 19.785742626636686))
    // the joint band of forty twenty-year stretches of it, as `multiYearBands` reads a world's
    // histories
    val reads = Vector.tabulate(40)(k => MarketSim.multiYearReadings(r.slice(k * 60, k * 60 + 5040)))
    val (c, edges) = MarketSim.recordBandJoint(reads, Vector.range(0, 8), MarketSim.MultiYearAlpha / 2.0)
    assertEquals(c, 0.48750000000000004)
    assertEquals(edges, Vector(
      (-0.2628711828928611, 0.013658019501475917),
      (0.828774741719819, 1.2935407944701058),
      (0.873770166713951, 1.7718478665236999),
      (0.3648760869405728, 0.5040042264737004),
      (7.142857142857143, 9.384920634920634),
      (0.42063492063492064, 1.7063492063492063),
      (1.7261904761904763, 2.7976190476190474),
      (3.3326720888712558, 22.019440587185084)))
  }

  // THE BUBBLE COUPLING's anchors are `bubblebust-2026-09-24.tsv`'s records, and the statistic
  // reads a hand-built series as stated: one 3-year run-up of +1.0 into a 50% fall counts, a high
  // without three years behind it does not, and a series with no 40% fall has no reading.
  test("the bubble coupling anchors are the fixture's records and the statistic reads as stated") {
    val rows = Paths.get("test-data/equity-anchors/bubblebust-2026-09-24.tsv").lines.toVector
      .filterNot(l => l.startsWith("#") || l.trim.isEmpty || l.startsWith("set	"))
      .map(_.split('	').toVector)
    def record(set: String, name: String, series: String): Double =
      rows.find(f => f(0) == set && f(1) == name && f(2) == series)
        .getOrElse(fail(s"fixture row [$set] $name $series missing"))(5).toDouble
    for (set, a, series) <- Vector(("sp500", MarketSim.SP500Anchors, "CRSP"),
                                   ("nasdaq", MarketSim.NasdaqAnchors, "IXIC+NDX")) do
      for (name, got) <- Vector(("bubble coupling 3y", a.bubbleCoupling), ("largest 3y run-up", a.runUp3y),
                                ("longest calm stretch", a.calmStretch)) do
        assertEqualsDouble(got, record(set, name, series), 1e-6, s"$set: $name against the record's")
      // the 250-session rung's era over the set's long window is this file's reading
      val (era, _, got) = MarketSim.VarRatio250Eras(MarketSim.vr250EraOf(a.vr250Eras, a.bubbleYears.toDouble))
      assertEqualsDouble(got, record(set, "variance ratio 250d", series), 5e-4, s"$set: the 250-session era $era")
    val ndx = MarketSim.NasdaqAnchors.reported.find(_.family == MarketSim.RowFamily.Coupling)
      .getOrElse(fail("the NDX's coupling is reported"))
    assertEqualsDouble(ndx.records(0), record("nasdaq", "bubble coupling 3y", "NDX"), 1e-6, "the NDX's coupling")
    // the run-up reads the best 3-year window and the calm stretch the longest run inside 20% of
    // the peak: 4 flat years, then +1.0 over 3 years, a 30% fall, then 2 flat years
    val hh = MarketSim.BubbleRunup
    val rr = Array.fill(4 * hh / 3)(0.0) ++ Array.fill(hh)(1.0 / hh) ++ Array(-0.4) ++ Array.fill(2 * hh / 3)(0.0)
    assertEqualsDouble(MarketSim.runUp3yOf(rr), 1.0, 1e-9, "run-up")
    assertEqualsDouble(MarketSim.calmStretchOf(rr), (4 * hh / 3 + hh + 1).toDouble, 0.5, "calm")
    assert(MarketSim.runUp3yOf(rr.take(hh - 1)).isNaN, "under three years, no run-up")
    assertEqualsDouble(MarketSim.calmStretchOf(Array.fill(100)(0.001)), 101.0, 0.5, "never 20% down")
    val h = MarketSim.BubbleRunup
    val r = Array.fill(h)(0.0) ++ Array.fill(h)(1.0 / h) ++ Array(-0.7) ++ Array.fill(h)(1.4 / h)
    val c = MarketSim.bubbleCouplingOf(r)
    assert(c > 0.0 && c < 1.0, s"coupling $c")
    assert(MarketSim.bubbleCouplingOf(Array.fill(4 * h)(0.001)).isNaN, "no 40% fall, no reading")
    val early = Array.fill(100)(0.01) ++ Array(-0.7) ++ Array.fill(4 * h)(0.0001)
    assert(MarketSim.bubbleCouplingOf(early).isNaN, "a peak without three years behind it")
  }

  // THE RATE ROWS' anchors are the fixture's records, and the statistic reads as stated: the mean
  // in percent and the share of sessions under the floor.
  test("the rate rows' anchors are the fixture's records and the statistic reads as stated") {
    for (set, a) <- sets do
      assertEquals(a.shortRate, row(set, "short rate %").head, s"$set: short rate")
      assertEquals(a.rateFloor, row(set, "rate floor share %").head, s"$set: floor share")
      assertEquals(MarketSim.recordBandYears(a, "short rate %"), a.rateYears, s"$set: horizon")
      assertEquals(a.postRate, row(set, "post-trough rate %").head, s"$set: post-trough rate")
      assertEquals(a.postFloor, row(set, "post-trough floor share %").head, s"$set: post-trough floor share")
      assertEquals(MarketSim.recordBandYears(a, "post-trough rate %"), a.rateYears,
        s"$set: the conditional rows read the rate window")
      assertEquals(a.bondDepth, row(set, "bond depth vs vol").head, s"$set: bond depth")
      assertEquals(MarketSim.recordBandYears(a, "bond depth vs vol"), a.bondYears, s"$set: bond horizon")
    val path = Array(0.0, 0.004, 0.005, 0.01, 0.02, 0.03, 0.04, 0.05)
    val rr = MarketSim.rateReadings(path)
    assertEqualsDouble(rr(0), 1.9875, 1e-12, s"mean ${rr(0)}")
    assertEqualsDouble(rr(1), 25.0, 1e-12, s"floor share ${rr(1)}")
  }

  // THE CONDITIONAL RATE ROWS on a hand path: two 20% declines whose post-trough windows overlap,
  // the union of the sessions after either trough (never the trough itself), the rate's mean and
  // floor share over them; NaN where no decline reaches 20%; and the paired resampler on a pinned
  // series, the values the Rust twin's `record_band_tests` pin.
  test("the conditional rate rows read the sessions after each trough and only those") {
    val px   = Array(1.0, 1.1, 0.8, 0.85, 0.9, 1.2, 1.0, 0.7, 0.9, 1.3)
    val rate = Array(0.05, 0.05, 0.05, 0.001, 0.002, 0.004, 0.006, 0.01, 0.02, 0.03)
    val rr = MarketSim.rateAfterReadings(px, rate)
    assertEqualsDouble(rr(0), 0.073 / 7.0 * 100.0, 1e-12, s"mean ${rr(0)}")
    assertEqualsDouble(rr(1), 300.0 / 7.0, 1e-12, s"floor ${rr(1)}")
    val calm = MarketSim.rateAfterReadings(Array(1.0, 1.1, 1.0, 1.05, 0.95, 1.2), rate.take(6))
    assert(calm(0).isNaN && calm(1).isNaN, "no decline, no reading")
    val r = (1 until px.length).map(i => math.log(px(i) / px(i - 1))).toArray
    val off = MarketSim.rateAfterOfReturns(r, rate.drop(1))
    assertEqualsDouble(off(0), rr(0), 1e-9, "off the returns, the first level dropped")
    assertEqualsDouble(off(1), rr(1), 1e-9, "and the rate aligned with it")
    // uniform draws, no transcendental, so both twins read the same bits
    val rng = new NumPyRNG(7L)
    val rs = Array.fill(700)((rng.nextDouble() - 0.52) * 0.04)
    val rates = Array.fill(700)(0.001 + 0.02 * rng.nextDouble())
    val reads = MarketSim.rateAfterResamples(rs, rates, 3, 5L)
    assertEquals(reads.length, 3)
    val pin = Vector(1.222787483729952, 12.5, 1.145010398988397, 21.951219512195124)
    for (got, want) <- Vector(reads(0)(0), reads(0)(1), reads(1)(0), reads(1)(1)).zip(pin) do
      assertEqualsDouble(got, want, 1e-12, s"$got vs $want")
  }

  // THE FLOOR BINDS once the mean is low: the default world's rate never reaches 0.5%, and the
  // same world at a 0.5% mean spends a share of its sessions there, which is what the row grades.
  test("the rate floor binds when the mean is low") {
    val seed = MarketSim.DefaultSeed
    val base = MarketSim.measure(MarketSim.simPaths(MarketSim.Defaults, 4, 30, seed), 30)
    val low  = MarketSim.Defaults.copy(rateMean = 0.005)
    val st   = MarketSim.measure(MarketSim.simPaths(low, 4, 30, seed), 30)
    assertEquals(base.rateFloor, 0.0, "the default's rate reaches the floor")
    assert(st.rateFloor > 5.0 && st.shortRate < base.shortRate,
      s"at a 0.5% mean the floor share reads ${st.rateFloor} and the mean ${st.shortRate} (default ${base.shortRate})")
  }

  test("the up-day share counts moving sessions only") {
    // two rises, one fall, two sessions that did not move
    assertEqualsDouble(MarketSim.upShareOf(Array(0.01, -0.02, 0.0, 0.03, 0.0)), 200.0 / 3.0, 1e-12)
    assert(MarketSim.upShareOf(Array(0.0, 0.0)).isNaN)
  }

  test("a percentile never contradicts the band") {
    for (set, a) <- sets; b <- a.recordBands do
      val (lo, hi) = b.band
      // the whole percentiles inside the joint band
      val pLo = math.ceil(100.0 * (0.5 - b.jointC)).toInt
      val pHi = math.floor(100.0 * (0.5 + b.jointC)).toInt
      val span = b.q(22) - b.q(0)
      for k <- 0 to 400 do
        val x = b.q(0) - 0.1 * span + 1.2 * span * k.toDouble / 400.0
        val p = b.percentile(x).getOrElse(fail("a number places"))
        assertEquals(b.misses(x), !(p >= pLo && p <= pHi), s"$set ${b.name}: $x placed at $p%")
      // just past an edge reads past it, never rounded back inside; the edge itself is in
      assert(b.percentile(hi + 1e-9 * math.max(math.abs(hi), 1.0)).exists(_ > pHi))
      assert(b.percentile(lo - 1e-9 * math.max(math.abs(lo), 1.0)).exists(_ < pLo))
      assert(!b.misses(hi) && !b.misses(lo))
      assertEquals(b.percentile(Double.NaN), None)
      assert(b.misses(Double.NaN), s"$set ${b.name}: not a number misses")
  }

  test("the ordinary-time ratio drops the declines and nothing else") {
    // `record_band_tests` pins the same series: a change here is a change there
    val calm = Array.tabulate(3000)(i => 0.002 * ((i % 7).toDouble - 3.0))
    assertEquals(MarketSim.outsideDeclines(calm).toVector, calm.toVector)
    assertEquals(java.lang.Double.doubleToRawLongBits(MarketSim.varianceRatioOutsideDeclines(calm, 60)),
                 java.lang.Double.doubleToRawLongBits(MarketSim.varianceRatio(calm, 60)))
    val r = Array.fill(300)(0.001) ++ Array.fill(10)(-0.035) ++ Array.fill(8)(0.05) ++ Array.fill(300)(0.001) ++
      Array.fill(9)(-0.03)
    val kept = MarketSim.outsideDeclines(r)
    assertEquals(kept.toVector, (r.take(300) ++ r.slice(310, 618)).toVector)
    assertEquals(kept.length, r.length - 19)
    val read = MarketSim.seriesReadings(r)
    assertEquals(read(16), MarketSim.varianceRatio(kept, 20))
    assertEquals(read(17), MarketSim.varianceRatio(kept, MarketSim.VarRatioQ))
    assertEquals(read(18), MarketSim.varianceRatio(kept, 120))
  }

  test("a pinned series reads the same in both twins") {
    // `record_band_tests` pins these same values; a change here is a change there
    val r = pinnedSeries
    assertEquals(MarketSim.seriesReadings(r), Vector(
      16.798312848172113, 17.02219625010289, -0.12963037209238956, 11.437126469063255,
      -0.022101390142453572, -0.012940593813227222, 0.7407002578651204, 29.603735914033912,
      50.766666666666666, 0.025507720490428657, 16.8, -15.548714909190897, -2.6641426084559097,
      0.6469573924082413, 0.46904973503687153, 0.8833716844931516,
      0.8943270631110527, 0.6089983492024865, 0.5064339955719278))
    assertEquals(MarketSim.yearVolPhaseMean(r), 16.862007639884688)
    val reads = MarketSim.recordResamples(r, 40, 7L)
    def med(v: Seq[Double]): Double = { val f = MarketSim.finiteSorted(v.toArray); f(f.length / 2) }
    assertEquals((0 until 19).toVector.map(k => med(reads.map(_(k)))), Vector(
      16.78655352771039, 16.877627553056403, -0.16675076546846718, 11.388024993784173,
      -0.02498629581122743, -0.01046514345997916, 0.7513339475330946, 29.880494878185225,
      50.63333333333333, 0.027222579780510212, 16.8, -26.478692229354827, -3.036702249727999,
      0.6332136135562098, 0.5270138283992784, 0.8999023015224383,
      0.8517750647589285, 0.7837385884301116, 0.7408734305624011))
    assertEquals(MarketSim.recordBandQuantiles(reads.map(_(10))), Vector(
      8.4, 8.4, 8.4, 8.4, 8.4, 8.4, 8.4, 16.8, 16.8, 16.8, 16.8, 16.8, 16.8, 16.8, 16.8,
      16.8, 16.8, 16.8, 25.2, 25.2, 33.6, 33.6, 33.6))
  }

  test("the bond stress share reads the same in both twins") {
    // `record_band_tests` pins these same values: a lone 6% fall never lifts the index past 0.5;
    // eight-session runs of -3% do
    val r = pinnedSeries
    assertEquals(MarketSim.bondStressShare(r), 0.0)
    val runs = Array.tabulate(r.length)(i => if (i % 97) >= 50 && (i % 97) < 58 then -0.03 else r(i))
    assertEquals(MarketSim.bondStressShare(runs), 6.004366812227074)
    val reads = MarketSim.bondStressResamples(runs, 40, 7L)
    def med(v: Seq[Double]): Double = { val f = MarketSim.finiteSorted(v.toArray); f(f.length / 2) }
    assertEquals(med(reads.map(_(0))), 5.858806404657933)
  }

  test("a banded row's real is the record and its miss the band") {
    val w  = MarketSim.namedWorld("0.24.4-nasdaq").get._1
    val a  = MarketSim.NasdaqAnchors
    val st = MarketSim.measure(MarketSim.simPaths(w, 12, 27, 20260918L), 27)
    val rows = MarketSim.fidelityRows(a, st, None, 27, 12, 20260918L, w)
    for r <- rows do
      a.recordBands.find(_.name == r.name) match
        case Some(b) =>
          assertEquals(r.real, b.record, s"${r.name}: real is the record")
          assertEquals(r.recordBand, Some(b.band))
          assertEquals(r.recordPctile, b.percentile(r.model))
          assertEquals(r.miss, b.misses(r.model), s"${r.name}: miss is the band's")
        case None =>
          assert(r.recordBand.isEmpty && r.recordPctile.isEmpty)
          assertEquals(r.real, r.target, s"${r.name}: an unbanded row's real is its anchor")
    val vr = rows.find(_.name == "variance ratio 60d").getOrElse(fail("row"))
    assertEquals(vr.target, 1.00, "the loss keeps its theory value")
    assert(vr.real < 0.9, s"and `real` is QQQ's own, ${vr.real}")
  }

  test("a horizon cut from the ensemble reads as a simulated one") {
    // the shorter horizons come from the ensemble's own paths (`Path.head`), bit for bit what
    // simulating them reads: the S&P's 72 years from a century, the Nasdaq's 27 from 80
    def bits(x: Double): Long = java.lang.Double.doubleToRawLongBits(x)
    for (recipe, set, years) <- Vector(("0.24.4", "sp500", 100), ("0.24.4-nasdaq", "nasdaq", 80)) do
      val w     = MarketSim.namedWorld(recipe).get._1
      val a     = MarketSim.anchorsNamed(set)
      val main  = MarketSim.simPaths(w, 8, years, 7L)
      val st    = MarketSim.measure(main, years)
      val cut   = MarketSim.horizonReadings(a, st, Some(main), years, 8, 7L, w, extremeToo = true)
      val fresh = MarketSim.horizonReadings(a, st, None, years, 8, 7L, w, extremeToo = true)
      assertEquals(cut.banded.keySet, fresh.banded.keySet)
      fresh.banded.foreach((n, v) => assertEquals(bits(cut.banded(n)), bits(v), s"$recipe $n"))
      fresh.extreme.foreach((n, xs) => assertEquals(cut.extreme(n).map(bits), xs.map(bits), s"$recipe $n"))
  }

  test("a banded row is read at its record's own horizon") {
    // the verdict ensemble runs a century; QQQ's band is a 27-year history's spread, read on
    // the LAST 27 years of each century (`recordWindow`)
    val w     = MarketSim.namedWorld("0.24.4-nasdaq").get._1
    val a     = MarketSim.NasdaqAnchors
    // 24 paths: at 8 the century's median kurtosis sat inside the 27 years' seed noise
    val sims  = MarketSim.simPaths(w, 24, 100, 7L)
    val st100 = MarketSim.measure(sims, 100)
    val st27  = MarketSim.measure(sims.map(_.tail(27)), 27)
    val rows  = MarketSim.fidelityRows(a, st100, None, 100, 24, 7L, w)
    def row(n: String) = rows.find(_.name == n).getOrElse(fail(s"no [$n] row")).model
    assertEquals(row("kurtosis"), st27.kurt, "read on the record's 27 years")
    assert(row("kurtosis") < st100.kurt, "a century's kurtosis runs higher")
    assertEquals(row("bond vol % (24y)"), st100.bondVol * 100.0,
      "an unbanded row keeps the verdict ensemble")
    // and every banded row says so: its `horizonYears` is the length it was read over, the
    // variance ratio's too, whose anchor group reads 25-year fund records
    for r <- rows if r.recordBand.isDefined do
      assertEquals(r.horizonYears, MarketSim.recordBandYears(a, r.name), r.name)
  }

  test("a band is read over the window its record spans") {
    // the variance ratio's anchor group reads 25-year fund records; its band is the index's
    for (set, a) <- sets; b <- a.recordBands do
      val r = lines.map(_.split('\t').toVector).find(r => r(0) == set && r(1) == b.name)
        .getOrElse(fail(s"fixture row [$set ${b.name}] missing"))
      // the whole years the window covers, counted in calendar months with both end months whole:
      // a window closing on December 31st spans its last year entire
      val ym = r(3).split("\\.\\.").map(d => d.take(4).toInt * 12 + d.slice(5, 7).toInt)
      val span = (ym(1) - ym(0) + 1) / 12
      if MarketSim.CpiEraRows.contains(b.name) then
        // rates per unit time read on the paths' own length: the century is longer than any path
        assert(MarketSim.recordBandYears(a, b.name) <= span, s"$set ${b.name}: read within ${r(3)}")
      else
        assertEquals(MarketSim.recordBandYears(a, b.name), span,
          s"$set ${b.name}: read over ${r(3)}")
  }

  test("a row's distance from its record is its band sd or its fitness term") {
    // what `-noregress` compares a candidate with the outgoing recipe on
    val a = MarketSim.NasdaqAnchors
    val w = MarketSim.namedWorld("0.24.4-nasdaq").get._1
    val st = MarketSim.measure(MarketSim.simPaths(w, 8, 27, 7L), 27)
    val ex = MarketSim.extremeScoreStats(a, 8, 7L, w)
    val (_, rows) = MarketSim.fitness(a, st, ex)
    val banded = MarketSim.bandedReadings(a, st, 27, 8, 7L, w)
    val d = MarketSim.recordDistances(a, rows, banded)
    assertEquals(d.length, rows.length)
    for ((name, dist), row) <- d.zip(rows) do
      assertEquals(name, row._1, "in fitness row order")
      a.recordBands.find(_.name == name) match
        case Some(b) =>
          // an unmeasurable reading (a leg the world does not run) is four sds out
          val v = banded(name)
          val want =
            if v.isFinite then MarketSim.SdRelRef * math.abs(b.percentileExact(v) - 50.0) / MarketSim.PctPerSd
            else 4.0 * MarketSim.SdRelRef
          assertEqualsDouble(dist, want, 1e-12, name)
        case None => assertEquals(dist, row._4, s"$name: the fitness term")
  }

  test("the exact percentile agrees with the verdict's inside the band and keeps a slope past it") {
    for (set, a) <- sets; b <- a.recordBands do
      val (lo, hi) = b.band
      // interior points: at an edge the verdict's rule never rounds back inside -- and a band
      // whose edge sits under half a percentile point from the resamples' end (the bond row's
      // one-row family) bumps a reading just inside it by up to one point rather than half
      for k <- 1 until 40 do
        val x = lo + (hi - lo) * k.toDouble / 40.0
        val rounded = b.percentile(x).getOrElse(fail("a number places"))
        val exact = b.percentileExact(x)
        assert(math.abs(exact - rounded) <= 1.0 + 1e-9, s"$set ${b.name}: $exact vs $rounded")
      val span = b.q(22) - b.q(0)
      assert(b.percentileExact(b.q(22) + span) > 100.0, b.name)
      assert(b.percentileExact(b.q(0) - span) < 0.0, b.name)
      assert(b.percentileExact(Double.NaN).isNaN)
  }

  test("a band prices its miss in its own sd") {
    for (set, a) <- sets do
      val targets = MarketSim.fitTargets(a).map(_._1)
      for b <- a.recordBands do
        val (lo, hi) = b.band
        assert(hi > lo, s"$set ${b.name}: a band with no width")
        // a band row with no reading would cost four sd on every candidate; an era row is reported
        assert(targets.contains(b.name) || a.eraRows.contains(b.name), s"$set ${b.name}: no reading")
      val b = a.recordBands(3)
      def term(x: Double): Double = MarketSim.recordBandTerms(a, Map(b.name -> x))(3)._2
      // past the joint band's edge, in the row's own p5-p95 sd
      val (lo, hi) = b.band
      val (s5, s95) = b.spread
      val sd = (s95 - s5) / 3.29
      assertEquals(term(lo), 0.0, "the edge is inside")
      assertEquals(term(0.5 * (lo + hi)), 0.0)
      assertEqualsDouble(term(hi + sd), MarketSim.SdRelRef, 1e-12, "one sd past")
      assertEqualsDouble(term(lo - 2.0 * sd), 2.0 * MarketSim.SdRelRef, 1e-12, "two sd short")
      assertEqualsDouble(term(Double.NaN), 4.0 * MarketSim.SdRelRef, 1e-12, "unmeasurable")
  }

  // THE VOLATILITY EXIT reads hand series as stated: a calm index is held throughout, so both rows
  // read zero; an index always past 2% volatility is in cash from the first session a decision
  // earns, so the timing row is buy-and-hold's growth with its sign turned.
  test("the volatility exit reads hand series as stated") {
    def day(r: Double) = MarketSim.VolExitDay(r, r, 0.0, 1.0)
    val calm = Vector.tabulate(600)(i => day(if i % 2 == 0 then 0.002 else -0.001))
    val calmRows = MarketSim.volExitOf(calm)
    assertEquals(calmRows.take(2), Vector(0.0, 0.0))
    assert(calmRows(2) > 0.0, s"a calm index that drifts up earns ${calmRows(2)} in its volatile fifth")
    val wild = Vector.tabulate(600)(i => day(if i % 2 == 0 then 0.03 else -0.031))
    val timing = MarketSim.volExitOf(wild)(0)
    assert(MarketSim.volExitOf(wild)(2) < 0.0, s"the volatile fifth of a series that falls when wild earns ${MarketSim.volExitOf(wild)(2)}")
    assert(timing > 0.0, "cash beats an index that loses in its swings")
    val start = MarketSim.VolExitWindow + 1
    assert(MarketSim.volExitOf(wild.take(start + MarketSim.DaysPerYear - 1))(0).isNaN)
  }

  // `monthEnds` reads the synthetic calendar's month ends in integer arithmetic; they are the month
  // ends of its formatted dates, at every length a path takes.
  test("month ends are the formatted calendar's") {
    for n <- Vector(1, 2, 21, 252, 6805, 14112, 25201, 40000) do
      val d = MarketSim.sessionDates(n, "")
      val want = (0 until n).filter(i => i + 1 == n || d(i).substring(0, 7) != d(i + 1).substring(0, 7)).toVector
      assertEquals(MarketSim.monthEnds(n), want, s"$n sessions")
    // and at every length to six years: a shorter path's dates are a longer one's first
    val d = MarketSim.sessionDates(1501, "")
    for n <- 0 until 1500 do
      val want = (0 until n).filter(i => i + 1 == n || d(i).substring(0, 7) != d(i + 1).substring(0, 7)).toVector
      assertEquals(MarketSim.monthEnds(n), want, s"$n sessions")
  }

  // The reported records come out in the set's order, each row under its record's window, read on
  // histories of the record's own length cut from the caller's ensemble; none is a fit target.  A
  // conditioned start reads the windows `gapFirstPassage` cuts, under a label carrying the start and
  // the histories' count.
  test("reported records read their own length and are never graded") {
    val recs = Vector(
      MarketSim.ReportedRecord(MarketSim.RowFamily.Coupling, "B 8y", 8, Vector(0.5)),
      MarketSim.ReportedRecord(MarketSim.RowFamily.Timing, "A 4y", 4, Vector(50.0, 5.0, 0.8, 1.0)),
      MarketSim.ReportedRecord(MarketSim.RowFamily.VolState, "C 4y", 4, Vector(0.0, 0.0, 0.0, 0.0, 0.0),
                               MarketSim.WindowStart.GapTop(50)))
    val a = MarketSim.NasdaqAnchors.copy(reported = recs)
    val w = MarketSim.Defaults
    val main = MarketSim.simPaths(w, MarketSim.ExtremeMinHistories, 8, MarketSim.DefaultSeed)
    val rows = MarketSim.reportedRecordRows(a, Some(main), 8, main.length, MarketSim.DefaultSeed, w)
    assertEquals(rows.take(5).map(r => (r.window, r.row.name)),
                 ("B 8y", "bubble coupling 3y") +: MarketSim.TimingRows.map(("A 4y", _)))
    // the conditioned record: its five rows under one label, read on the first-passage cuts
    val q = MarketSim.gapThreshold(main, 50)
    val cuts = main.flatMap(p => MarketSim.gapFirstPassage(p, 4, q))
    assert(cuts.length >= MarketSim.ExtremeMinHistories / 2, s"${cuts.length} cuts")
    val label = s"C 4y from a start in the gap's top 50% (${cuts.length} of ${main.length} histories)"
    assertEquals(rows.drop(5).map(_.row.name), MarketSim.VolStateRows)
    assert(rows.drop(5).forall(_.window == label), label)
    for (r, k) <- rows.drop(5).zipWithIndex do
      val xs = cuts.map(p => MarketSim.volStateOf(MarketSim.volStateDaysOfPath(p))(k)).filter(!_.isNaN)
      val fin = xs.filter(_.isFinite).sorted
      assertEquals(r.row.model, if fin.isEmpty then Double.NaN else fin(fin.size / 2), r.row.name)
      assertEquals((r.row.horizonYears, r.row.nHistories), (4, xs.size))
      assertEquals(r.row.aggregation, "single-history")
      assert(r.row.ratio.isEmpty && r.row.recordBand.isEmpty)
    val xs = main.map(p => MarketSim.timingOfPath(p.tail(4).price)(2)).filter(!_.isNaN)
    val sorted = xs.filter(_.isFinite).sorted
    assertEquals(rows(3).row.model, sorted(sorted.size / 2))
    assertEquals((rows(3).row.horizonYears, rows(3).row.nHistories), (4, xs.size))
    assert(rows(3).row.historyBand.isDefined, "a timing row has its joint band")
    val fit = MarketSim.fitTargets(MarketSim.NasdaqAnchors).map(_._1).toSet
    assert(MarketSim.MultiYearRows.forall(n => !fit.contains(n)), "the Nasdaq's QQQ window is reported, not graded")
    assert(MarketSim.MultiYearLongRows.forall(fit.contains))
  }

  // THE CPI PERSISTENCE ROW's anchors are `cpipersist-2026-10-12.tsv`'s records, one per set, read
  // on the world's histories of the set's CPI window
  test("the CPI persistence anchors are the fixture's records") {
    val rows = Paths.get("test-data/equity-anchors/cpipersist-2026-10-12.tsv").lines.toVector
      .filterNot(l => l.startsWith("#") || l.trim.isEmpty || l.startsWith("set\t"))
      .map(_.split('\t').toVector)
    assertEquals(rows.length, 2, "one row per set")
    for (set, a) <- sets do
      val f = rows.find(f => f(0) == set && f(1) == MarketSim.CpiPersistenceRow)
        .getOrElse(fail(s"fixture row [$set] missing"))
      assertEqualsDouble(a.cpiPersistence, f(5).toDouble, 1e-6, s"$set against the record's")
      assertEquals(MarketSim.recordBandYears(a, MarketSim.CpiPersistenceRow), a.cpiYears)
      assert(MarketSim.ExtremeTargets.contains(MarketSim.CpiPersistenceRow))
  }

  // THE TIMING ROWS' anchors are the fixture's records; a hand series reads as stated; the joint
  // band holds the histories it is read from; and a pinned path reads the same in both twins.
  test("the timing anchors are the fixture's records and the statistic reads as stated") {
    val rows = Paths.get("test-data/equity-anchors/timing-2026-09-30.tsv").lines.toVector
      .filterNot(l => l.startsWith("#") || l.trim.isEmpty || l.startsWith("set\t"))
      .map(_.split('\t').toVector)
    assertEquals(rows.length, 16, "four rows: the S&P's CRSP, the Nasdaq's splice, CRSP and NDX")
    def record(set: String, name: String, series: String): Double =
      rows.find(f => f(0) == set && f(1) == name && f(2) == series)
        .getOrElse(fail(s"fixture row [$set] $name $series missing"))(5).toDouble
    val graded = Vector(("sp500", MarketSim.SP500Anchors, "CRSP"), ("nasdaq", MarketSim.NasdaqAnchors, "IXIC+NDX"))
    for (set, a, series) <- graded; (name, got) <- MarketSim.TimingRows.zip(a.timing) do
      assertEqualsDouble(got, record(set, name, series), 1e-6, s"$set: $name against the record's")
      assertEquals(MarketSim.recordBandYears(a, name), a.timingYears)
    // the Nasdaq's reported records: CRSP's and the NDX's, by the window's series
    val reportedTiming = MarketSim.NasdaqAnchors.reported.filter(_.family == MarketSim.RowFamily.Timing)
    for rec <- reportedTiming; (name, got) <- MarketSim.TimingRows.zip(rec.records) do
      val series = rec.window.takeWhile(_ != ' ')
      assertEqualsDouble(got, record("nasdaq", name, series), 1e-6, s"nasdaq reported $series: $name")
    // 40 months up 2%, a 30% fall over three months, a climb: a decline the rule is partly out of
    val up = Vector.iterate(1.0, 40)(_ * 1.02)
    val top = up.last
    val x = (up ++ Vector(top * 0.95, top * 0.85, top * 0.70) ++ Vector.iterate(top * 0.70 * 1.03, 30)(_ * 1.03)).toArray
    val r = MarketSim.timingOfMonthly(x)
    assert(r(0).isFinite && r(0) > 0.0 && r(0) < 100.0, s"avoided ${r(0)}")
    assert(r(2) > 0.0, s"exits ${r(2)}")
    val u = MarketSim.timingOfMonthly(Array.tabulate(60)(m => math.pow(1.02, m)))
    assert(u(0).isNaN && u(1).isNaN && u(2) == 0.0 && u(3).isNaN, u.toString)
    val rng = new NumPyRNG(20260930L)
    val reads = Vector.fill(1000)(Vector.fill(4)(rng.randn()))
    val bands = MarketSim.timingBands(reads)
    val inside = reads.count(v => MarketSim.TimingRows.zip(v).forall((n, x) => { val (lo, hi) = bands(n); x >= lo && x <= hi }))
    assert(inside >= 940 && inside <= 960, s"$inside of 1000 inside every band")
    assert(MarketSim.timingBands(reads.take(10)).isEmpty)
    // `timing_tests` pins these same values; a change here is a change there
    val p = MarketSim.simPaths(MarketSim.Defaults, 1, 40, 20260930L).head
    val pin = Vector(64.3574300622633, 4.6344206835310064, 0.825, -0.22650691581297608)
    for (got, want) <- MarketSim.timingOfPath(p.price).zip(pin) do assertEqualsDouble(got, want, 1e-12, s"$got vs $want")
  }
