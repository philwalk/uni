package uni.apps

import munit.FunSuite
import scala.concurrent.duration.*
import uni.data.*

/**
 * Contracts on the report machinery itself — no fixture, no ensemble. The Rust twin carries the
 * same checks in `contract_tests`.
 */
class MarketSimContractSuite extends FunSuite:

  // The worst-crash runaway test simulates 1000 path-centuries -- half of them twice, since
  // `fidelityRows` re-simulates the ensemble for its percentile pass.  It runs ~25 s on a
  // local Mac and crossed munit's 30 s default on a GitHub macOS runner, which is ~1.7x
  // slower.  Nothing here is on the clock; the margin was the defect.
  override val munitTimeout: Duration = 120.seconds

  test("judgeDistance reads each row in the judge's units") {
    // A held row's distance is the judge's: percentile points from the band's middle where the row
    // has a record band, the log ratio to the target where it has none, nothing for an extreme row
    // or a name that is no row, and the furthest a row can be when the reading is missing.
    val a  = MarketSim.anchorsNamed("nasdaq")
    val st = MarketSim.measure(MarketSim.simPaths(MarketSim.Defaults, 4, 30, 11L), 30)
    val band   = a.recordBands.find(_.name == "kurtosis").get
    val banded = Map("kurtosis" -> band.record)
    val atRecord = MarketSim.judgeDistance(a, "kurtosis", st, banded).get
    assert(math.abs(atRecord - math.abs(band.percentileExact(band.record) - 50.0)) < 1e-12, atRecord)
    assertEquals(MarketSim.judgeDistance(a, "kurtosis", st, Map.empty), Some(50.0))
    val (_, get, target, _) = MarketSim.fitTargets(a).find(_._1 == "tail hedge corr").get
    assertEquals(MarketSim.judgeDistance(a, "tail hedge corr", st, banded),
      Some(math.abs(MarketSim.lnDet(get(st) / target))))
    assertEquals(MarketSim.judgeDistance(a, "worst crash %", st, banded), None)
    assertEquals(MarketSim.judgeDistance(a, "no such row", st, banded), None)
  }

  test("gate classes are recorded in the verdict's own order") {
    // A search checkpoint records the classes feasibility read, so a resume can refuse an archive
    // admitted under another standard. The order is the verdict's printed one whatever the flag
    // said, so the twins write one text and a resume compares like with like.
    val spelt = MarketSim.gateClassesLabel(MarketSim.parseGate("fidelity,mechanism"))
    assertEquals(spelt, "realism,mechanism,fidelity")
    assertEquals(spelt, MarketSim.gateClassesLabel(MarketSim.parseGate("all")))
    assertEquals(MarketSim.gateClassesLabel(MarketSim.GateDefault), "realism,mechanism")
  }

  test("indexed names keep their width and their history") {
    // The padding is a promise about SORT ORDER, and it is only kept if every name a batch writes
    // is the same width. The floor at 3 is the other half of the contract: it is what keeps every
    // ensemble of 1000 or fewer reading exactly as it did before the width became variable.
    assertEquals(MarketSim.indexedName("f.tsv", 7, MarketSim.indexWidth(99)), "f-007.tsv")
    assertEquals(MarketSim.indexedName("f.tsv", 7, MarketSim.indexWidth(999)), "f-007.tsv")
    assertEquals(MarketSim.indexedName("f.tsv", 7, MarketSim.indexWidth(1999)), "f-0007.tsv")
    // one batch, one width, whatever the index inside it
    val w = MarketSim.indexWidth(1999)
    for k <- Seq(0, 999, 1000, 1999) do
      assertEquals(MarketSim.indexedName("f.tsv", k, w).length, "f-0000.tsv".length)
  }

  test("every searchable range contains every frozen world") {
    // A range that excludes a shipped world is a search that cannot reach the model: `margin`
    // shipped at 0.006 from 0.19.1 while the range stopped at 0.004, so for eleven releases
    // `-calibrate` could not propose the value the default itself uses and every candidate-vs-
    // default line it printed was across a boundary the candidate could not cross.  The same
    // class as the `fundVol` range that hid a defect for four releases.  Releases AND recipes:
    // a frozen row is permanent, so this must not be scoped to the ones today's gate still likes.
    val worlds = MarketSim.Releases.map((v, w) => (v, w)) ++ MarketSim.Recipes.map((n, w, _) => (n, w))
    for (nm, lo, hi, _, get) <- MarketSim.CalibrateRanges; (label, w) <- worlds do
      val v = get(w)
      // in the search's coordinates, where a cap's range is off to its tightest
      val (c, clo, chi) = (MarketSim.searchCoord(nm, v), MarketSim.searchCoord(nm, lo), MarketSim.searchCoord(nm, hi))
      assert(c >= clo && c <= chi,
        s"$nm = $v in $label is outside its -calibrate range [$lo, $hi]: the search cannot reach " +
        "a world the model has shipped")
  }

  test("a searched cap's off sits beside its loose caps") {
    // the tightness is 0 at off and small for a loose cap; the inverse is off at 0 and a cap above
    // it, so a step from off is a loose cap and never the tightest
    def bits(x: Double): Long = java.lang.Double.doubleToRawLongBits(x)
    for nm <- MarketSim.SearchInvDials do
      assertEquals(bits(MarketSim.searchCoord(nm, 0.0)), bits(0.0), nm)
      assertEquals(bits(MarketSim.fromSearchCoord(nm, 0.0)), bits(0.0), nm)
      assert(MarketSim.fromSearchCoord(nm, 1e-6) > 1e3, s"$nm: a small step is a loose cap")
      assert(math.abs(MarketSim.searchCoord(nm, 0.01) - math.log(2.0)) < 1e-15)
      val ys = Vector(0.05, 0.2, 0.7, 1.5, 2.4, 4.6)
      ys.foldLeft(Double.PositiveInfinity): (last, y) =>
        val x = MarketSim.fromSearchCoord(nm, y)
        assert(x > 0.0 && x < last, s"$nm: tighter as the coordinate rises")
        assert(math.abs(MarketSim.searchCoord(nm, x) - y) < 1e-12, s"$nm: round trip at $y")
        x
      val (_, lo, hi, _, _) = MarketSim.CalibrateRanges.find(_._1 == nm).getOrElse(fail(s"$nm: searched"))
      assert(lo == 0.0 && hi > 0.0, s"$nm: off to the tightest cap")
  }

  test("the searchable dials are in the order both twins agree on") {
    // `-calibrate` draws one uniform per dial from a single stream in table order, so the order
    // IS part of the sampler: permute it and the same seed yields a different world.  The Rust
    // twin's table was permuted at positions 15-23 through 0.24.1, which is why the two disagreed
    // on `-calibrate`'s per-sample loss while agreeing byte for byte on `-validate` and
    // `-fitness`.  A search archive's columns are in this order too.
    assertEquals(MarketSim.CalibrateRanges.map(_._1), MarketSim.CalibrateDialOrder,
      "the searchable dial order changed; CALIBRATE_DIAL_ORDER in the Rust twin must match")
  }

  test("the search never fits an identity parameter") {
    // An identity parameter describes WHICH ASSET this is, and `-crossasset` grades the bond
    // relations by moving one. Letting the search fit it makes that grader circular — and the
    // range row that would do it is one line, added in a moment when the loss looks improvable.
    val searched = MarketSim.CalibrateRanges.map(_._1)
    for p <- MarketSim.IdentityParams do
      assert(!searched.contains(p),
        s"`$p` is an identity parameter (a real fund's measured number) and must not be in " +
        "-calibrate's ranges: a value chosen to reduce loss describes no asset anyone can buy, " +
        "and -crossasset would then grade the search's own choice")
  }

  test("a shifted range is the same ensemble") {
    // `-emitfrom` is only safe to chunk with because a shifted range reproduces the paths the
    // unshifted run would have written at those indices. If this drifts, two chunks of one job
    // silently stop being one ensemble.
    val w    = MarketSim.Defaults
    val all  = MarketSim.simPaths(w, 6, 2, 12345L)
    val tail = MarketSim.simPathRange(w, 4, 2, 2, 12345L)
    assertEquals(tail(0).price.toSeq, all(4).price.toSeq)
    assertEquals(tail(1).price.toSeq, all(5).price.toSeq)
  }

  test("the fidelity targets partition into equity and bond") {
    // Every fidelity target must be classified as equity or bond, exactly once. The subset check
    // this replaces caught renames but not ADDITIONS: a new equity target would simply never
    // appear in the equity section, and a shorter table reads as a shorter list of concerns.
    val expected = (MarketSim.EquityTargets ++ MarketSim.BondTargets).sorted
    val actual   = MarketSim.fitTargetsAll(MarketSim.SP500Anchors).map(_._1).sorted
    assertEquals(actual, expected,
      "the fidelity targets and EquityTargets + BondTargets are no longer the same set. A target " +
      "was added, removed or renamed: classify it in one list (and only one) so the equity " +
      "section cannot silently lose or miss a row.")
  }

  test("the anchor groups partition the fidelity targets") {
    // Every fidelity target must carry exactly one anchor horizon, or `-noise` silently skips
    // it -- the same silent-shrinkage failure the equity/bond partition guards against, on the
    // horizon axis.
    val expected = MarketSim.anchorGroups(MarketSim.SP500Anchors).flatMap(_._3).sorted
    val actual   = MarketSim.fitTargets(MarketSim.SP500Anchors).map(_._1).sorted
    assertEquals(actual, expected,
      "the fidelity targets and the anchor groups are no longer the same set. A target was " +
      "added, removed or renamed: give it a horizon in exactly one anchor group, so the noise " +
      "report cannot silently skip it.")
  }

  test("every anchor set grades exactly the same targets") {
    // An anchor set that omits a target would silently drop it from the loss and from `-noise`,
    // and a set that names one that does not exist would fail only when that row was reached.
    // Both are the silent-shrinkage failure the partition tests above guard against, on the ASSET
    // axis -- which only exists because 0.21.0 made the asset a parameter.
    // A set may grade fewer rows only by REPORTING them (`Anchors.reported`): the Nasdaq's
    // equity-window multi-year rows, read against QQQ there; and its era rows (`Anchors.eraRows`),
    // banded rows `reportedRows` carries instead.
    val reference = MarketSim.fitTargetsAll(MarketSim.SP500Anchors).map(_._1)
    for a <- MarketSim.AnchorSets do
      val want = reference.filter(n => a.multiYear.isDefined || !MarketSim.MultiYearRows.contains(n))
        .filterNot(a.eraRows.contains)
      for n <- a.eraRows do
        assert(a.recordBands.exists(_.name == n) && reference.contains(n),
          s"[${a.name}] era row [$n] must be a banded fidelity target")
      assertEquals(MarketSim.fitTargets(a).map(_._1), want,
        s"anchor set [${a.name}] grades a different set of targets than SP500Anchors does. " +
        "Every set must cover the same rows, or the loss means something different depending " +
        "on which index you passed.")
      assertEquals(MarketSim.anchorGroups(a).flatMap(_._3).sorted, want.sorted,
        s"anchor set [${a.name}]'s groups do not cover its targets.")
      assert(a.multiYear.isDefined ||
             a.reported.exists(r => r.family == MarketSim.RowFamily.MultiYear && r.years == a.equityYears),
        s"[${a.name}] neither grades nor reports its equity window's multi-year rows")
  }

  test("the S&P anchor set still holds the values every release before 0.21.0 hard-coded") {
    // The refactor that made the asset a parameter must not have moved the default world's
    // targets. These are the literals that were in `FitTargets` before it took an argument; if
    // one changes, `-validate` changes for every consumer who never asked for a different index.
    //
    // TWO have moved since, deliberately, and both for the same reason -- the anchor was not the
    // statistic the model computes:
    //   `medDepth`   -27.1 -> -21.4 (0.22.0), the record's median at a 20% threshold where the
    //                model measures 15%+ episodes;
    //   `worstDepth` -56.8 -> -84.1 (0.22.1), the worst of 1954-2026, a window that opens AFTER
    //                the 1929-32 decline setting the record's worst, where the model computes the
    //                worst over a whole history.
    // `EpisodeAnchorSuite` re-derives both from `test-data/equity-anchors/episodes-2026-08-29.tsv`
    // and pins the evidence for what each one used to be. A future move of any value here needs the
    // same treatment: measured, recorded, re-derivable. `vol` moved a third time (2026-11-05): the
    // row reads the recent era, CRSP 2009-2024, with its band; see `RecordBandSuite`.
    val a = MarketSim.SP500Anchors
    assertEquals(a.vol, 18.5)         // CRSP 2009-2024, lag-free, 2026-11-05
    assertEquals(a.retVol, 0.643)     // the lag-free record, 2026-10-23
    assertEquals(a.kurt, 20.5)        // the lag-free record, 2026-10-23
    assertEquals(a.ac1, 0.285)        // re-read lag-free 2026-10-23; see AmplifierAnchorSuite
    assertEquals(a.ac20, 0.210)       // re-read lag-free 2026-10-23; see AmplifierAnchorSuite
    assertEquals(a.crashes, 20.7)
    assertEquals(a.medDepth, -21.5)   // re-measured in 0.22.0, lag-free 2026-10-23; see above
    assertEquals(a.worstDepth, -84.1) // re-anchored in 0.22.1; see above
    assertEquals(a.volBand, (15.0, 21.1)) // the recent era's 5th-95th, 2026-11-05
    assertEquals(a.retVolBand, (0.31, 1.09))
  }

  test("the Nasdaq anchor set is the measured QQQ vector, not the S&P's") {
    // Guards the transcription. Every value is QQQ 1999-03-10..2026-08-20 on the fixture's own
    // definitions, fresh-start peak seeding -- see the constant's own note for why that window
    // and not `w2001`, whose mid-bear opening reads 40.1 crashes/century against this 25.6.
    val a = MarketSim.NasdaqAnchors
    assertEquals(a.vol, 26.90)
    assertEquals(a.retVol, 0.38)
    assertEquals(a.kurt, 9.55)
    assertEquals(a.crashes, 25.6)
    assertEquals(a.medDepth, -22.8)
    assertEquals(a.worstDepth, -83.0)
    assert(a.vol > MarketSim.SP500Anchors.vol,
      "the Nasdaq is more volatile than the S&P; if this fails the two sets have been swapped")
    assert(a.kurt < MarketSim.SP500Anchors.kurt,
      "QQQ's 27-year kurtosis is BELOW the CRSP century's -- a shorter window holds fewer 1987s")
  }

  test("the drawdown-shape episode definition is the one the consumer measures with") {
    // A hand-built path with ONE episode, so the definition is pinned rather than described.
    // Peak at index 2, one -20% session, a grind to the trough at 5, recovery to a new high at 8.
    // This exists because the definition now lives in two repos: the consumer measures the same
    // statistic, and a second copy of a definition is a copy free to drift.
    val px = Array(100.0, 105.0, 110.0, 88.0, 86.0, 84.0, 95.0, 105.0, 112.0)
    val eps = MarketSim.ddEpisodes(px, 0.10)
    assertEquals(eps.size, 1, s"expected one episode, got ${eps.map(_.depth)}")
    val e = eps.head
    // trough is index 5 (84 against a running peak of 110): 84/110 - 1
    assertEqualsDouble(e.depth, 84.0 / 110.0 - 1.0, 1e-12)
    // underwater runs 3..7 inclusive — index 8 is the first bar back at a new high
    assertEquals(e.decline, 3, "decline is first-underwater to trough, inclusive")
    assertEquals(e.recovery, Some(3), "recovery is trough to last-underwater, inclusive")
    assertEquals(e.underwater, 5)
    // the worst session is 110 -> 88, and the leg runs from the bar BEFORE the first underwater
    // one, so the total is log(84/110) and the share is log(88/110) / log(84/110).
    assertEqualsDouble(e.worstDayShare, math.log(88.0 / 110.0) / math.log(84.0 / 110.0), 1e-12)
  }

  test("a drawdown-shape episode still underwater at the end is censored, not dropped") {
    // Its depth and decline count; its recovery does not. Dropping it would bias every duration
    // downward by discarding exactly the longest episodes.
    val px = Array(100.0, 120.0, 90.0, 85.0, 88.0)
    val eps = MarketSim.ddEpisodes(px, 0.10)
    assertEquals(eps.size, 1)
    assertEquals(eps.head.recovery, None, "an unrecovered episode must report no recovery")
    assert(eps.head.depth < -0.10, "its depth still counts")
  }

  test("the cross-asset verdict requires coverage") {
    // The three-way branch behind the ladder's verdict line. INCONCLUSIVE exists because a
    // relation that graded nothing was not tested, and an in-support miss outranks it.
    assertEquals(MarketSim.crossAssetVerdict(0, 0, Vector(("a", 3), ("b", 1))), ("PASS", true))
    assertEquals(MarketSim.crossAssetVerdict(1, 0, Vector(("a", 3), ("b", 0))), ("FAIL", false),
      "a real miss outranks empty coverage")
    assertEquals(MarketSim.crossAssetVerdict(0, 0, Vector(("a", 3), ("b", 0))), ("INCONCLUSIVE", false),
      "zero graded cells must not read as PASS")
    assertEquals(MarketSim.crossAssetVerdict(0, 1, Vector(("a", 3), ("b", 1))), ("EDGE", false),
      "a cell within noise of a band edge must not read as PASS")
    assertEquals(MarketSim.crossAssetVerdict(1, 1, Vector(("a", 3), ("b", 1))), ("FAIL", false),
      "a resolved miss outranks an unresolved edge")
  }

  test("the trading halt is absent at zero, and the frozen release rows inherit that") {
    // The halt consumes no random draws, so `haltLimit = 0` has to reproduce every earlier world
    // BIT-IDENTICALLY -- that is what makes it addable without re-searching the calibration. The
    // release rows must carry 0 for the same reason the jump channel's fields do: no release
    // before this one had the mechanism, and a row claiming otherwise would restate today's model
    // under yesterday's version number.
    MarketSim.Releases.filter(_._1 < "0.21.0").foreach: (name, w) =>
      assertEquals(w.haltLimit, 0.0, s"release row $name must carry no halt")
    assert(MarketSim.Defaults.haltLimit > 0.0, "the shipped world runs WITH the halt")
  }

  test("a halted session prints the floor exactly, and defers the rest to the next one") {
    // The whole difference from the numerical guard: a halt DEFERS, it does not cancel. Drive one
    // market far past its floor with a single enormous sell order and nothing else, and the
    // shortfall has to reappear.
    val floor = math.log(1.0 - 0.25)
    val m = new MarketSim.Market(0.0, 0.0, 1.0, 0.0, 1.0, 0.25)
    val first = m.step(0.0, -1.0)
    assertEqualsDouble(first, floor, 1e-12, "the halted session prints the floor, not the order")
    assertEquals(m.haltDays, 1)
    // Second session: the deferred remainder (-1.0 - floor) is still below the floor, so it halts
    // again rather than arriving all at once. The cascade IS the mechanism.
    val second = m.step(0.0, 0.0)
    assertEqualsDouble(second, floor, 1e-12, "the deferred pressure halts the next session too")
    assertEquals(m.haltDays, 2)
  }

  test("the halt is decline-only, and leaves an ordinary session untouched") {
    // Large advances keep the bare numerical guard: the real asymmetry is one-sided, and inventing
    // an upside halt would be a fudge wearing a mechanism's name.
    val m = new MarketSim.Market(0.0, 0.0, 1.0, 0.0, 1.0, 0.25)
    assertEqualsDouble(m.step(0.0, 0.01), 0.01, 1e-12, "an ordinary session is not touched")
    assertEquals(m.haltDays, 0)
    assertEqualsDouble(m.step(0.0, 0.40), 0.40, 1e-12, "an advance past the floor's size is not halted")
    assertEquals(m.haltDays, 0)
  }

  test("the tail-floor check is not vacuous: the 0.21.0 world fails it") {
    // The reason this check exists. `clampPct` measures the guard against ALL sessions, where it is
    // negligible by construction -- 0.000% in the world below -- while the guard was authoring one
    // in ten of that world's deep-tail sessions. A gate row that passes everywhere is not a test,
    // so this pins that the row DISCRIMINATES: off, it fails; on, it passes.
    // At the world the defect was FOUND in -- pinned via the release table, because the live
    // `Defaults` kept moving (the valuation cycle softened single-session extremes enough that
    // the un-halted guard stopped binding there, which is a property of that world, not a loss
    // of the row's discrimination).
    val base = MarketSim.Releases.find(_._1 == "0.22.1").map(_._2)
      .getOrElse(fail("no 0.22.1 release row"))
    val off = MarketSim.measure(MarketSim.simPaths(
      base.copy(haltLimit = 0.0), 60, 100, MarketSim.DefaultSeed), 100)
    val on  = MarketSim.measure(MarketSim.simPaths(
      base, 60, 100, MarketSim.DefaultSeed), 100)
    assert(off.tailFloorPct > 2.0,
      s"without the halt the guard must still shape the tail, read ${off.tailFloorPct}%")
    assertEqualsDouble(on.tailFloorPct, 0.0, 1e-12,
      "with the halt the guard must not touch the tail at all")
    assert(off.clampPct < 0.02,
      "and the OLD check must pass in that same world -- which is why it missed this")
  }

  test("ExtremeTargets names fidelity targets that exist") {
    // A name that matches nothing classifies no row, so the target it was meant to protect goes
    // back to being reported as a ratio -- silently, and only where someone reads the table.
    val names = MarketSim.fitTargets(MarketSim.SP500Anchors).map(_._1).toSet
    for n <- MarketSim.ExtremeTargets do
      assert(names.contains(n),
        s"ExtremeTargets names [$n], which is not a fidelity target. Rename it with the target, " +
        "or the row is graded as a per-path value again.")
  }

  test("an extreme row carries a percentile and no ratio; a per-path row the reverse") {
    // The invariant the sidecar rests on. A consumer must be able to tell the two apart from the
    // DATA -- `ratio: null` is what stops the division being made by accident, and a row that
    // carried both would let it be made anyway.
    val w    = MarketSim.Defaults
    val a    = MarketSim.SP500Anchors
    val st   = MarketSim.measure(MarketSim.simPaths(w, 60, 100, MarketSim.DefaultSeed), 100)
    val rows = MarketSim.fidelityRows(a, st, None, 100, 60, MarketSim.DefaultSeed, w)
    assertEquals(rows.map(_.name), MarketSim.fitTargets(a).map(_._1),
      "every fidelity target must produce exactly one row, in report order")
    for r <- rows do
      if MarketSim.ExtremeTargets.contains(r.name) then
        assert(r.ratio.isEmpty,
          s"[${r.name}] is an ensemble extreme and must carry no ratio: model/real grades the " +
          "ensemble size, not the model")
        assert(r.pctile.isDefined, s"[${r.name}] must carry a percentile in the ratio's place")
        if MarketSim.isMultiYear(r.name) then
          assertEquals(r.aggregation, "single-history")
          val window =
            if MarketSim.MultiYearRows.contains(r.name) then a.equityYears
            else if MarketSim.TimingRows.contains(r.name) then a.timingYears
            else if MarketSim.BondCrashRows.contains(r.name) then a.bondCrashYears
            else if MarketSim.ProfitDeclineRows.contains(r.name) then a.profitYears
            else a.bubbleYears
          assertEquals(r.horizonYears, window, s"[${r.name}]'s own window")
          val (lo, hi) = r.historyBand.getOrElse(fail(s"[${r.name}] must carry its joint band"))
          assertEquals(r.miss, !(r.real >= lo && r.real <= hi), s"[${r.name}]")
        else
          assert(r.historyBand.isEmpty, s"[${r.name}]")
          assertEquals(r.aggregation, "ensemble-extreme")
          assertEquals(r.horizonYears, MarketSim.anchorHorizons(a)(r.name),
            s"[${r.name}]'s percentile must be read at its own anchor's horizon, which for the " +
            "tail is its own window and NOT the equity window")
      else
        assert(r.ratio.isDefined, s"[${r.name}] is a per-path value and must carry its ratio")
        assert(r.pctile.isEmpty, s"[${r.name}] is not an extreme and must not claim a percentile")
        assertEquals(r.aggregation, "per-path")
  }

  test("the worst-crash LEVEL runs away with the ensemble; the published percentile does not") {
    // WHY the row carries no ratio, pinned so the fix cannot be undone as cosmetic. `worstDepth`
    // is a minimum over every episode in the POOLED ensemble while the anchor is the deepest
    // episode of ONE history, so it deepens without bound as paths grow. The percentile is an
    // estimate of a fixed quantity and is stable over the same range. Both halves are asserted:
    // a test that only checked the percentile was stable would also pass if it were constant
    // because nothing was being measured.
    val w    = MarketSim.Defaults
    val a    = MarketSim.SP500Anchors
    val name = "worst crash %"
    def at(paths: Int): (Double, MarketSim.FidelityRow) =
      val st = MarketSim.measure(MarketSim.simPaths(w, paths, 100, MarketSim.DefaultSeed), 100)
      val r  = MarketSim.fidelityRows(a, st, None, 100, paths, MarketSim.DefaultSeed, w)
        .find(_.name == name).getOrElse(fail(s"no [$name] row"))
      (st.worstDepth, r)
    val (lvlSmall, small) = at(100)
    val (lvlLarge, large) = at(400)
    // COMPARED IN LOGS.  The run-away is unbounded but PERCENT depth is not -- it saturates at
    // -100%, and at 400 paths every world is already there (0.23.1 -99.62, 0.24.0 -99.65), so a
    // margin in points measures the floor rather than the run-away.
    def logDepth(lvl: Double): Double = math.log(1.0 + lvl / 100.0)
    assert(logDepth(lvlLarge) < logDepth(lvlSmall) - 0.5,
      f"the pooled minimum must still run away with the ensemble or this test asserts nothing: " +
      f"$lvlSmall%.2f%% at 100 paths, $lvlLarge%.2f%% at 400")
    val (pSmall, pLarge) = (small.pctile.getOrElse(fail("no percentile at 100 paths")),
                            large.pctile.getOrElse(fail("no percentile at 400 paths")))
    // The tolerance is the estimator's own noise, not drift: an INTERIOR percentile estimated
    // from n histories carries binomial sd ~ sqrt(p(1-p)/n) -- about 4 points at n=100 -- where
    // the pooled minimum's movement is unbounded in n.
    assert(math.abs(pLarge - pSmall) <= 10,
      s"the published percentile must be stable over the range the level runs away across: " +
      s"$pSmall% at 100 paths, $pLarge% at 400")
    assertEquals(small.miss, large.miss,
      s"and its verdict must not depend on the ensemble size: $pSmall% at 100 paths, $pLarge% at 400")
  }

  test("an extreme row with too few histories reports n/a and a MISS, never a clean bill") {
    // One history reads 0% or 100% and neither is a measurement. The failure being prevented is
    // the 0.22.1 one on a new axis: `miss: false` on a statistic that could not be measured, in
    // the one field a consumer reads to decide whether to trust the file.
    val w    = MarketSim.Defaults
    val a    = MarketSim.SP500Anchors
    val st   = MarketSim.measure(MarketSim.simPaths(w, 1, 100, MarketSim.DefaultSeed), 100)
    val r    = MarketSim.fidelityRows(a, st, None, 100, 1, MarketSim.DefaultSeed, w)
      .find(_.name == "worst crash %").getOrElse(fail("no worst crash % row"))
    assert(r.pctile.isEmpty, s"one history cannot place a record, read ${r.pctile}")
    assert(r.miss, "an unplaceable record must report a miss, not a pass")
  }

  test("the loss grades an extreme row by the median single-history reading, and it binds") {
    // `fitness` must price the converging statistic the caller supplies -- never `worstDepth`,
    // the pooled minimum, whose distance from a one-history anchor tracks the ensemble size.
    // Three pins: the two statistics actually differ here (or the test cannot tell them apart),
    // the loss row carries the supplied median, and the term is nonzero at the shipped defaults
    // -- a term that cannot bind is the recurring failure class in this file.
    val w   = MarketSim.Defaults
    val a   = MarketSim.SP500Anchors
    val st  = MarketSim.measure(MarketSim.simPaths(w, 20, 100, MarketSim.DefaultSeed), 100)
    val ext = MarketSim.extremeScoreStats(a, 20, MarketSim.DefaultSeed, w)
    val med = ext.getOrElse("worst crash %", fail("no scored median for worst crash %"))
    assert(math.abs(med - st.worstDepth) > 3.0,
      f"median $med%.2f%% and pooled minimum ${st.worstDepth}%.2f%% must differ at this size, " +
      "or this test cannot tell which one the loss priced")
    val row = MarketSim.fitness(a, st, ext)._2.find(_._1 == "worst crash %")
      .getOrElse(fail("no worst crash % loss row"))
    assertEqualsDouble(row._2, med, 1e-12, "the loss row must carry the median, not the minimum")
    // The term DISCRIMINATES: with the disaster channel off the century tail is too shallow and
    // the term prices it; at the adopted defaults it is smaller.  This is what makes the tail
    // term the thing that FOUND the adopted world, and what a cosmetic revert would undo.  The
    // contrast is a fifth since 0.24.0 (it was a half): the leverage cycle's cascades carry a
    // share of the century tail the disasters used to carry alone.
    val offW  = w.copy(disasterRate = 0.0)
    val offSt = MarketSim.measure(MarketSim.simPaths(offW, 20, 100, MarketSim.DefaultSeed), 100)
    val offRow = MarketSim.fitness(a, offSt,
        MarketSim.extremeScoreStats(a, 20, MarketSim.DefaultSeed, offW))._2
      .find(_._1 == "worst crash %").getOrElse(fail("no worst crash % loss row"))
    assert(offRow._4 > row._4 * 1.2,
      f"the tail term must price the disaster-off world's shallow century tail well above the " +
      f"adopted world's: off ${offRow._4}%.4f vs on ${row._4}%.4f")
    // supplied exactly at the anchor the term is zero -- pins that the supplied value is priced
    val zeroed = MarketSim.fitness(a, st, Map("worst crash %" -> a.worstDepth))._2
      .find(_._1 == "worst crash %").getOrElse(fail("no worst crash % loss row"))
    assertEqualsDouble(zeroed._4, 0.0, 1e-12)
    // and a missing entry prices as unmeasurable, never as agreement
    val missing = MarketSim.fitness(a, st, Map.empty)._2
      .find(_._1 == "worst crash %").getOrElse(fail("no worst crash % loss row"))
    assert(missing._4 > 1.0,
      f"an unsupplied extreme stat must price as unmeasurable (weight x 4), read ${missing._4}%.4f")
  }

  test("the disaster channel is absent at zero, and the frozen release rows inherit that") {
    // Mirrors the trading-halt test: the channel's draws come from their own stream, so rate 0
    // must reproduce the pre-disaster path BIT-IDENTICALLY whatever the other disaster dials say,
    // and every frozen release row must carry rate 0 -- no release before 0.22.1 had the
    // mechanism.
    val off  = MarketSim.Defaults.copy(disasterRate = 0.0)
    val off2 = off.copy(disasterSize = 9.9, disasterLen = 0.1, disasterRecover = 0.9,
                        disasterRecLen = 0.1)
    val a = MarketSim.simulate(off, 4, MarketSim.DefaultSeed)
    val b = MarketSim.simulate(off2, 4, MarketSim.DefaultSeed)
    assert(a.price.sameElements(b.price),
      "at rate 0 every other disaster dial must be inert, bit for bit")
    // Engagement is checked on the DIAGNOSTIC over a real horizon, not on a short path's bytes:
    // at 0.6/century a 4-year path usually holds no disaster, and the channel leaving such a path
    // untouched is the design, not a defect.
    val on = MarketSim.simPaths(MarketSim.Defaults, 4, 100, MarketSim.DefaultSeed)
    assert(on.map(_.disasters).sum > 0,
      "the adopted default must actually strike within four centuries at this seed")
    // The channel shipped in 0.22.1, so only the releases BEFORE it must inherit rate 0.
    for (v, w) <- MarketSim.Releases if v < "0.22.1" do
      assertEqualsDouble(w.disasterRate, 0.0, 1e-12,
        s"release $v predates the disaster channel and must inherit rate 0")
  }

  test("the disaster channel discriminates on the statistic it was added for") {
    // The channel exists to move the CENTURY-WORST distribution, which no gate-passing dial
    // setting could reach (the sweep of 2026-08-30: recovery, bubble-drag, stress, depth, value,
    // jumpvar, haltlimit, volofvol, volpersist and fundvol all left the median at -58..-61).
    // Pinned so it cannot regress to inert: at the adopted defaults the median single-century
    // worst must be at least 8 points deeper than with the channel off, on the same seed.
    val a   = MarketSim.SP500Anchors
    val on  = MarketSim.extremeScoreStats(a, 40, MarketSim.DefaultSeed, MarketSim.Defaults)
    val off = MarketSim.extremeScoreStats(a, 40, MarketSim.DefaultSeed,
                MarketSim.Defaults.copy(disasterRate = 0.0))
    val (mOn, mOff) = (on("worst crash %"), off("worst crash %"))
    assert(mOn < mOff - 8.0,
      f"the adopted channel must deepen the median century-worst materially: on $mOn%.1f%% " +
      f"vs off $mOff%.1f%%")
  }

  test("the valuation cycle is absent at zero, and the frozen release rows inherit that") {
    // The cycle consumes no draws, so share 0 + cap 0 must reproduce the pre-cycle path
    // BIT-IDENTICALLY whatever the other cycle dials say, and every release before 0.23.0 must
    // carry both at 0.
    val off  = MarketSim.Defaults.copy(beliefShare = 0.0, capYears = 0.0)
    val off2 = off.copy(beliefYears = 0.3, capWindow = 0.5)
    val a = MarketSim.simulate(off, 4, MarketSim.DefaultSeed)
    val b = MarketSim.simulate(off2, 4, MarketSim.DefaultSeed)
    assert(a.price.sameElements(b.price),
      "at share 0 and cap 0 every other cycle dial must be inert, bit for bit")
    // The cycle shipped in 0.23.0, so only the releases BEFORE it must inherit share 0 and cap 0.
    for (v, w) <- MarketSim.Releases if v < "0.23.0" do
      assert(w.beliefShare == 0.0 && w.capYears == 0.0,
        s"release $v predates the valuation cycle and must inherit share 0 and cap 0")
  }

  test("the valuation cycle discriminates on the statistic it was added for") {
    // Dispersion is why the channel exists: every dial sweep at the 0.22.1 world left
    // sd log(p/fair) at 0.095-0.11 against the record proxy's 0.24-0.41.  Pinned so the channel
    // cannot regress to inert: the adopted default must read at least 0.08 above the cycle-off
    // world on the same seed, and must sit inside its own gate band.
    val on  = MarketSim.measure(MarketSim.simPaths(MarketSim.Defaults, 40, 100,
                MarketSim.DefaultSeed), 100)
    val off = MarketSim.measure(MarketSim.simPaths(
                MarketSim.Defaults.copy(beliefShare = 0.0, capYears = 0.0), 40, 100,
                MarketSim.DefaultSeed), 100)
    assert(on.valDisp > off.valDisp + 0.08,
      f"the cycle must move dispersion materially: on ${on.valDisp}%.3f vs off ${off.valDisp}%.3f")
    assert(on.valDisp > MarketSim.ValDispBand._1 && on.valDisp < MarketSim.ValDispBand._2,
      f"the adopted default must sit inside its own band, read ${on.valDisp}%.3f")
    assert(off.valDisp < MarketSim.ValDispBand._1,
      f"the cycle-off world must FAIL the band, or the row does not discriminate: ${off.valDisp}%.3f")
  }

  test("the asymmetry dials are inert in every frozen release") {
    // Every release predates them, so the frozen rows carry leverage 0 and downShock 0 -- and
    // jumpSkew 0.4, the CONSTANT those releases compiled in, which is that dial's off-position
    // rather than 0.
    // Adopted in 0.23.0, so only the releases BEFORE it carry the off-positions.
    for (v, w) <- MarketSim.Releases if v < "0.23.0" do
      assert(w.leverage == 0.0 && w.downShock == 0.0 && w.jumpSkew == 0.4 &&
             w.newsRate == 0.0 && w.newsSize == 0.0 && w.refugeDays == 0.0,
        s"release $v predates the asymmetry mechanisms and must carry 0 / 0 / 0.4 / 0 / 0 / 0")
  }

  test("the satellite dials are inert in every frozen release") {
    for (v, w) <- MarketSim.Releases do
      assert(w.satBeta == 0.0 && w.satIdio == 0.0 && w.satCycleSd == 0.0,
        s"release $v predates the satellite leg and must carry 0 / 0")
    // The engagement contract's off half: no satellite series exists to consume, and no
    // logSat column is written (schema 8 makes the column conditional on the dial).
    val p = MarketSim.simulate(MarketSim.Defaults, 2, MarketSim.DefaultSeed)
    assert(p.sat.isEmpty, "satBeta 0 must produce no satellite series")
  }

  test("the channel rows are placed only when the channel runs, and see a wrong channel") {
    // The channel rows are not decoration: a leg or a bar that is materially wrong must read
    // outside the record on every history, and a channels-off world must carry none of these
    // rows at all.  Without the second half the first is cheap -- a row that never appears
    // cannot be wrong.
    val a = MarketSim.SP500Anchors
    def placed(w: MarketSim.World): (MarketSim.WorldStats, Vector[MarketSim.HistoryRow]) =
      val sims = MarketSim.simPaths(w, 8, 40, MarketSim.DefaultSeed)
      val st   = MarketSim.measure(sims, 40)
      (st, MarketSim.historyRows(a, st, sims, 40, 8, MarketSim.DefaultSeed, w))
    val (off, rowsOff) = placed(MarketSim.Defaults)
    assert(off.sat.isEmpty && off.bars.isEmpty)
    val namesOff = rowsOff.map(_.name) ++ MarketSim.gateChecks(a, off).map(_._1)
    assert(!namesOff.exists(n => n.startsWith("satellite") || n.startsWith("bar ")),
      "a channels-off world must carry no channel rows")

    val on = MarketSim.Defaults.copy(satBeta = 1.2, satIdio = 0.77, rangeScale = 0.63,
                                     rangeDown = 0.09, volIdio = 0.34)
    val (stOn, rowsOn) = placed(on)
    assert(stOn.sat.isDefined && stOn.bars.isDefined)
    assert(rowsOn.count(_.name.startsWith("satellite")) == MarketSim.SatelliteRows.size,
      "the satellite is placed on its full relational vector")
    assert(rowsOn.exists(_.name.startsWith("bar ")))
    assert(!MarketSim.gateChecks(a, stOn).exists(g => g._1.startsWith("satellite") || g._1.startsWith("bar ")),
      "the channel levels are placement rows, not gates")

    // A leg at more than twice its anchored beta is not a second index: every history reads it
    // above the record.
    val (_, rowsB) = placed(on.copy(satBeta = 2.6))
    val beta = rowsB.find(_.name == "satellite beta").getOrElse(fail("no satellite beta row"))
    assert(beta.record.exists(r => beta.reads.forall(_ > r + 0.5)), s"a 2.6-beta leg reads ${beta.reads} against ${beta.record}")
    // A bar sampled at a wildly wrong scale is not a bar.
    val (_, rowsW) = placed(on.copy(rangeScale = 2.0))
    val range = rowsW.find(_.name == "bar range vs cc vol").getOrElse(fail("no bar range row"))
    assert(range.record.exists(r => range.reads.forall(_ > r + 0.5)), s"a 3x-scale bar reads ${range.reads} against ${range.record}")
  }

  test("the range channel is inert in every frozen release") {
    for (v, w) <- MarketSim.Releases do
      assert(w.rangeScale == 0.0 && w.rangeDown == 0.0,
        s"release $v predates the range channel and must carry 0 / 0")
    // Off half: no bars exist.  On half: the extremes bracket every bar -- the sidecar's
    // canary is blind to this dial until it joins the world block, so these are the guards.
    val off = MarketSim.simulate(MarketSim.Defaults, 2, MarketSim.DefaultSeed)
    assert(off.logHi.isEmpty && off.logLo.isEmpty)
    val on = MarketSim.simulate(MarketSim.Defaults.copy(rangeScale = 0.63), 2, MarketSim.DefaultSeed)
    assertEquals(on.logHi.length, on.price.length)
    var prev = math.log(on.price(0))
    for i <- on.price.indices do
      val c = math.log(on.price(i))
      assert(on.logHi(i) >= math.max(prev, c) - 1e-9 && on.logLo(i) <= math.min(prev, c) + 1e-9,
        s"bar $i extremes must bracket open and close")
      prev = c
  }

  test("the volume channel is inert in every frozen release") {
    for (v, w) <- MarketSim.Releases do
      assert(w.volIdio == 0.0, s"release $v predates the volume channel and must carry 0")
    // Off half: no series.  On half: filled, finite, and volume leaves the RANGE series
    // bit-identical -- the channels share nothing but the sampled bar itself.
    val off = MarketSim.simulate(MarketSim.Defaults, 2, MarketSim.DefaultSeed)
    assert(off.logVolume.isEmpty)
    val barsOnly = MarketSim.simulate(MarketSim.Defaults.copy(rangeScale = 0.63), 2,
                                      MarketSim.DefaultSeed)
    val on = MarketSim.simulate(MarketSim.Defaults.copy(rangeScale = 0.63, volIdio = 0.34), 2,
                                MarketSim.DefaultSeed)
    assertEquals(on.logVolume.length, on.price.length)
    assert(on.logVolume.forall(_.isFinite))
    assert(on.logHi.sameElements(barsOnly.logHi), "volume must not move the sampled bars")
    assert(on.logLo.sameElements(barsOnly.logLo))
  }

  test("the asymmetry dials discriminate on their own statistics") {
    // Each mechanism moves the statistic it was added for, materially, on the same seed --
    // measured as the ADOPTED default against the same world with that one mechanism off.
    val dw = MarketSim.Defaults
    val on = MarketSim.measure(MarketSim.simPaths(dw, 40, 100, MarketSim.DefaultSeed), 100)
    val loff = MarketSim.measure(MarketSim.simPaths(dw.copy(leverage = 0.0),
                 40, 100, MarketSim.DefaultSeed), 100)
    assert(on.levCorr < loff.levCorr - 0.03,
      f"leverage 0.12 must deepen the leverage corr materially: ${on.levCorr}%.3f vs ${loff.levCorr}%.3f")
    val noff = MarketSim.measure(MarketSim.simPaths(dw.copy(newsRate = 0.0),
                 40, 100, MarketSim.DefaultSeed), 100)
    assert(on.semiExcess > noff.semiExcess + 1.5,
      f"the news channel must raise the downside excess materially: ${on.semiExcess}%.2f vs ${noff.semiExcess}%.2f")
    val roff = MarketSim.measure(MarketSim.simPaths(dw.copy(refugeDays = 0.0),
                 40, 100, MarketSim.DefaultSeed), 100)
    assert(on.tailHedge > roff.tailHedge + 0.10,
      f"refugeDays 1 must weaken the calm-day stock-bond coupling materially: ${on.tailHedge}%.2f vs ${roff.tailHedge}%.2f")
    val ds = MarketSim.measure(MarketSim.simPaths(dw.copy(downShock = 0.05),
               40, 100, MarketSim.DefaultSeed), 100)
    assert(ds.semiExcess > on.semiExcess + 1.0,
      f"downShock 0.05 must raise the downside excess materially: ${ds.semiExcess}%.2f vs ${on.semiExcess}%.2f")
  }

  test("-atrelease resolves every frozen release and the current default, and nothing else") {
    for (v, w) <- MarketSim.Releases do
      assertEquals(MarketSim.releaseWorld(v), Some(w), s"release $v must resolve to its frozen world")
    assertEquals(MarketSim.releaseWorld(MarketSim.Version), Some(MarketSim.Defaults),
      "the current version must resolve to the shipped default")
    assertEquals(MarketSim.releaseWorld("0.0.0"), None, "an unknown version must not resolve")
    // A version row resolves with NO anchor set (the caller's -anchors stands); a recipe resolves
    // with the set it was verified against; a recipe name must never shadow a version.
    for (v, w) <- MarketSim.Releases do
      assertEquals(MarketSim.namedWorld(v), Some((w, None)))
    for (n, w, a) <- MarketSim.Recipes do
      assertEquals(MarketSim.namedWorld(n), Some((w, Some(a))), s"recipe $n must resolve with its anchors")
      assert(!MarketSim.Releases.exists(_._1 == n), s"recipe $n shadows a release version")
      val _ = MarketSim.anchorsNamed(a)   // dies on an unknown set
    assertEquals(MarketSim.namedWorld("0.0.0-nasdaq"), None, "an unknown recipe must not resolve")
  }

  test("the frozen 0.23.0 row is the shipped default for as long as the version is 0.23.0") {
    // The row was frozen when 0.23.1 development opened.  Until a default moves, the literal and
    // `Defaults` must agree field for field, or `-atrelease 0.23.0` under the next binary would
    // reproduce a world 0.23.0 never shipped.  (Once `Version` moves on, `releaseWorld` no longer
    // reaches `Defaults` for 0.23.0 and this test compares the row with itself.)
    val row = MarketSim.Releases.find(_._1 == "0.23.0").map(_._2).getOrElse(fail("no 0.23.0 row"))
    if MarketSim.Version == "0.23.0" then
      assertEquals(row, MarketSim.Defaults, "the 0.23.0 row has drifted from the shipped default")
  }

  test("the frozen 0.24.4 world is the shipped default and the channel recipe emits everything") {
    if MarketSim.Version == "0.24.4" then
      assertEquals(MarketSim.V0_24_4, MarketSim.Defaults, "the frozen 0.24.4 world has drifted from the shipped default")
    val (w, a) = MarketSim.namedWorld("0.24.4-sp500-channels").getOrElse(fail("no S&P channel recipe"))
    assertEquals(a, Some("sp500"))
    assert(w.macroPanel == 1 && w.satBeta > 0.0 && w.rangeScale > 0.0 && w.volIdio > 0.0 &&
             w.overnight > 0.0 && w.divYield > 0.0 && w.basket == 8,
      "the recipe exists to name an S&P world that emits every channel and the panel")
  }

  test("the Nasdaq recipe is the frozen 0.23.0 world with exactly the published dials moved") {
    // Pins the recipe to the docs' "A Nasdaq world that passes the gate" and to the ANCHORED
    // channel dials, so neither can drift under a retune: the recipe is built on the frozen row
    // and differs from it in these nine fields only.
    val (name, w, a) = MarketSim.Recipes.find(_._1 == "0.23.0-nasdaq").getOrElse(fail("no Nasdaq recipe"))
    val base = MarketSim.Releases.find(_._1 == "0.23.0").map(_._2).getOrElse(fail("no 0.23.0 row"))
    assertEquals(a, "nasdaq")
    assertEquals(w, base.copy(depth = 10.0, drift = 0.105, jumpVar = 0.02, fundVol = 0.06,
                              satBeta = 1.2, satIdio = 0.77, rangeScale = 0.63, rangeDown = 0.09,
                              volIdio = 0.34),
      s"$name must differ from the frozen 0.23.0 world in the nine published dials only")
    assert(w.rangeScale > 0.0 && w.satBeta > 0.0 && w.volIdio > 0.0,
      "the recipe exists to name a world that emits every channel")
  }

  test("the open recipe is the Nasdaq recipe with exactly the open and the re-anchored bar dials moved") {
    val (_, base, _) = MarketSim.Recipes.find(_._1 == "0.23.0-nasdaq").getOrElse(fail("no Nasdaq recipe"))
    val (_, w, a)    = MarketSim.Recipes.find(_._1 == "0.23.1-nasdaq").getOrElse(fail("no open recipe"))
    assertEquals(a, "nasdaq")
    assertEquals(w, base.copy(overnight = 0.22, rangeScale = 0.78, rangeDown = 0.13, divYield = 0.78),
      "0.23.1-nasdaq must differ from 0.23.0-nasdaq in the open, the two bar dials and the dividend only")
    assertEquals(base.overnight, 0.0, "the 0.23.0 recipe keeps its bars byte for byte: no open")
  }

  test("the basket recipe is the frozen 0.23.0 world with exactly the basket dials moved") {
    val (_, w, a) = MarketSim.Recipes.find(_._1 == "0.23.1-basket").getOrElse(fail("no basket recipe"))
    val base = MarketSim.Releases.find(_._1 == "0.23.0").map(_._2).getOrElse(fail("no 0.23.0 row"))
    assertEquals(a, "sp500")
    assertEquals(w, base.copy(basket = 8, basketBeta = 1.56, basketSector = 1.1, basketIdio = 0.9, basketGaps = 6.0,
                              divYield = 2.95))
  }

  test("the Nasdaq basket recipe is the 0.23.1 Nasdaq world with exactly the basket dials moved") {
    val (_, w, a)    = MarketSim.Recipes.find(_._1 == "0.23.1-nasdaq-basket").getOrElse(fail("no Nasdaq basket recipe"))
    val (_, base, _) = MarketSim.Recipes.find(_._1 == "0.23.1-nasdaq").getOrElse(fail("no open recipe"))
    assertEquals(a, "nasdaq")
    // The S&P set's basket dials do NOT transport: the eight correlate more with QQQ than with
    // SPY, so the sector's own noise falls, and the level-3 rows want more per-name tail.
    assertEquals(w, base.copy(basket = 8, basketBeta = 1.37, basketSector = 0.7, basketIdio = 0.85,
                              basketGaps = 8.0))
    val (_, sp, _) = MarketSim.Recipes.find(_._1 == "0.23.1-basket").getOrElse(fail("no S&P basket recipe"))
    assertNotEquals(w.basketSector, sp.basketSector)
    assertNotEquals(w.basketBeta, sp.basketBeta)
  }

  test("valuation dispersion grows with the window, so the verdict reads a century") {
    // The defect `GateYears` closes: sd log(p/fair) is the sample sd of a slowly reverting gap, so
    // it GROWS with the measurement window, and a fixed floor read at the caller's -years graded
    // the horizon, not the world.  On the fair-value start the gap walked, 0.11 at 30 years
    // against 0.21 at 100 on the 0.24.1 world; from the stationary start a 30-year window still
    // reads 0.11-0.14 against 0.19 on the default.
    val old      = MarketSim.releaseWorld("0.24.1").getOrElse(fail("0.24.1 must resolve"))
    val shortOld = MarketSim.measure(MarketSim.simPaths(old, 24, 30, MarketSim.DefaultSeed), 30).valDisp
    val longOld  = MarketSim.measure(MarketSim.simPaths(old, 24, MarketSim.GateYears,
                     MarketSim.DefaultSeed), MarketSim.GateYears).valDisp
    assert(shortOld < longOld * 0.8,
      f"on the walk the short horizon read well below the century's: 30y $shortOld%.3f vs 100y $longOld%.3f")
    val w     = MarketSim.Defaults
    val short = MarketSim.measure(MarketSim.simPaths(w, 24, 30, MarketSim.DefaultSeed), 30).valDisp
    val long  = MarketSim.measure(MarketSim.simPaths(w, 24, MarketSim.GateYears,
                  MarketSim.DefaultSeed), MarketSim.GateYears).valDisp
    assert(short < long * 0.8,
      f"a 30-year window reads less of a slow gap's spread than a century: 30y $short%.3f vs 100y $long%.3f")
  }

  test("the verdict ensemble is pinned to the calibration horizon") {
    // Every verdict surface -- gate classes, fidelity table, sidecars -- grades at the
    // calibration horizon whatever -years the caller simulates; -emitgate 0 is the one explicit
    // opt-out.  At the defaults the verdict ensemble IS the report ensemble.
    assertEquals(MarketSim.verdictSpec(false, 200, 200, 100), (200, 100))
    assertEquals(MarketSim.verdictSpec(false, 200, 200, 30), (200, MarketSim.GateYears))
    assertEquals(MarketSim.verdictSpec(true, 200, 40, 33), (200, MarketSim.GateYears))
    assertEquals(MarketSim.verdictSpec(true, 50, 300, 33), (300, MarketSim.GateYears))
    assertEquals(MarketSim.verdictSpec(true, 200, 300, 100), (300, MarketSim.GateYears))
    assertEquals(MarketSim.verdictSpec(true, 0, 40, 33), (40, 33))
  }

  test("a news channel past the diffusion budget is refused") {
    // The news channel displaces diffusive variance, so past newsRate * newsSize^2 =
    // 252 * SigmaN^2 there is none left: the price runs on jumps alone and the bar channels'
    // world level (realized sd over the MEAN diffusion sd) has no denominator.  Such a world is
    // refused at the CLI, not clamped into a NaN bar -- and a search pulls its proposals inside.
    val dw = MarketSim.Defaults
    assert(MarketSim.newsBudgetRefusal(dw.newsRate, dw.newsSize, 1.0).isEmpty)
    assert(MarketSim.newsBudgetRefusal(0.0, 1.0, 1.0).isEmpty, "rate 0 is the channel off")
    assert(MarketSim.newsBudgetRefusal(1.3, 0.097, 1.0).isEmpty, "just inside the budget")
    assert(MarketSim.newsDampAt(1.3, 0.10, 1.0) <= 0.0, "past it the damp clamps to nothing")
    assert(MarketSim.newsDampAt(1.3, 0.10, 1.25) > 0.0, "a scaled diffusion has budget left for it")
    val why = MarketSim.newsBudgetRefusal(1.3, 0.10, 1.0).getOrElse(fail("past the budget is refused"))
    assert(why.contains("0.0975"), why)
    def hi(name: String): Double =
      MarketSim.CalibrateRanges.find(_._1 == name).map(_._3).getOrElse(fail(s"no range for $name"))
    // the ranges' corner is past the budget; a search pulls its size back inside
    val corner = MarketSim.newsSizeWithinBudget(hi("newsRate"), hi("newsSize"), 1.0)
    assert(corner < hi("newsSize"))
    assert(MarketSim.newsBudgetRefusal(hi("newsRate"), corner, 1.0).isEmpty)
    assertEquals(MarketSim.newsSizeWithinBudget(1.3, 0.05, 1.0), 0.05, "inside it is untouched")
    assertEquals(MarketSim.newsSizeWithinBudget(0.0, 1.0, 1.0), 1.0, "and so is the channel off")
  }

  // `-worldset` refuses through `usage`, which exits; swap the exit for a throw so a refusal is
  // assertable.  The same pattern `ArgsParserCoverageSuite` uses.
  private case class ExitCalled(code: Int) extends Throwable

  private def refusal[A](body: => A): String =
    val origErr = System.err
    val baos = new java.io.ByteArrayOutputStream()
    System.setErr(new java.io.PrintStream(baos, true))
    val origExit = uni.cli.ArgsParser.exitFn
    uni.cli.ArgsParser.exitFn = code => throw ExitCalled(code)
    try
      body
      fail("the loader accepted a file it should refuse")
    catch case ExitCalled(_) => baos.toString("UTF-8")
    finally
      System.setErr(origErr)
      uni.cli.ArgsParser.exitFn = origExit

  private def memberFile(body: Seq[String]): String =
    val f = java.nio.file.Files.createTempFile("worldset", ".json")
    val text = (Seq("[", "  {", "    \"member\": 0,", "    \"seededFrom\": \"current\",",
                    "    \"score\": 0.000000,", "    \"worstRow\": \"none\",",
                    "    \"world\": {", body.mkString(",\n"), "    }", "  }", "]")).mkString("\n")
    java.nio.file.Files.write(f, text.getBytes("UTF-8"))
    f.toFile.deleteOnExit()
    f.toString

  test("the depth memory's keys are optional: absent they load off, present as written") {
    val d = MarketSim.Defaults
    def pairOf(f: Seq[String], k: String): Option[String] = f.indexOf(k) match
      case -1 => None
      case i  => f.lift(i + 1)
    val off = MarketSim.worldSetArgs(memberFile(MarketSim.worldJsonBody(d)), 0)
    val on = d.copy(ext = d.ext.copy(depthMem = 1.5, depthMemHalf = 0.4, depthMemPower = 1.5, depthMemStd = 0.3,
                                     depthMemGuard = 0.9, depthMemGuardEnd = 1.5, depthMemNorm = 0.1))
    val b = MarketSim.worldJsonBody(on)
    val got = MarketSim.worldSetArgs(memberFile(b), 0)
    for (flag, dflt, want) <- Vector(("-depthmem", "0", 1.5), ("-depthmemhalf", "0.5", 0.4),
                                     ("-depthmempower", "1", 1.5), ("-depthmemstd", "0", 0.3),
                                     ("-depthmemguard", "0", 0.9), ("-depthmemguardend", "0", 1.5),
                                     ("-depthmemnorm", "0", 0.1)) do
      assertEquals(pairOf(off, flag), Some(dflt), flag)
      assertEquals(pairOf(got, flag), Some(MarketSim.ef(want)), flag)
    val keys = b.map(_.trim.drop(1).takeWhile(_ != '"'))
    val absent = MarketSim.OptionalWorldKeys.count((k, _) => !keys.contains(k))
    assertEquals(got.length, (b.length + absent) * 2)
  }

  test("-worldset reads a member back as exactly the flags that wrote it") {
    // THE LOADER RESTS ON ONE RULE: a world block's key IS its flag name, lowercased.  Assert it
    // over every dial rather than trusting it -- a dial whose flag does not follow the rule makes
    // `-worldset` die on an unrecognized argument, loudly, but only for whoever runs a member next.
    val body = MarketSim.worldJsonBody(MarketSim.Defaults)
    val keys = body.map(_.trim.drop(1).takeWhile(_ != '"'))
    val got = MarketSim.worldSetArgs(memberFile(body), 0)
    // the optional keys the body leaves out (their dials off) load at their off value, after the
    // body's own
    val absent = MarketSim.OptionalWorldKeys.count((k, _) => !keys.contains(k))
    assertEquals(got.length, (body.length + absent) * 2,
      "a flag and a value for every dial, the absent optional keys at their off value")
    assertEquals(got.grouped(2).map(_.head).toVector.take(body.length), keys.map("-" + _.toLowerCase))
    val vals = got.grouped(2).map(_.last).toVector
    assertEquals(vals(keys.indexOf("depth")), MarketSim.ef(MarketSim.Defaults.depth))
    assert(!vals(keys.indexOf("crowd")).startsWith("\""), "a mode name loses its quotes")
  }

  test("a world block that is not exactly this binary's dials is refused, never defaulted") {
    // A dial the file omits would take the shipped default and be a DIFFERENT world wearing a
    // member's name, which is the one failure a consumer could not see.
    val full = MarketSim.worldJsonBody(MarketSim.Defaults)
    val short = refusal(MarketSim.worldSetArgs(memberFile(full.filterNot(_.contains("\"volOfVol\""))), 0))
    assert(short.contains("missing [volOfVol]"), short)
    val extra = refusal(MarketSim.worldSetArgs(memberFile(full :+ "    \"noSuchDial\": 1.0"), 0))
    assert(extra.contains("unknown [noSuchDial]"), extra)
    val absent = refusal(MarketSim.worldSetArgs(memberFile(full), 7))
    assert(absent.contains("-worldindex 7 is not in"), absent)
  }

  test("a draw allots by weight with largest remainders and numbers its seeds from the base") {
    val text = "[\n  {\n    \"member\": 0,\n    \"coverageWeight\": 1.0,\n  },\n  {\n    \"member\": 4,\n" +
      "    \"coverageWeight\": 2.50,\n  },\n  {\n    \"member\": 7,\n    \"coverageWeight\": 0.5,\n  }\n]\n"
    assertEquals(
      MarketSim.worldSetDraw(text, "t", 5, 10L),
      Right("draw\tmember\tseed\tcoverageWeight\n0\t0\t10\t1.0\n1\t4\t11\t2.50\n2\t4\t12\t2.50\n" +
        "3\t4\t13\t2.50\n4\t7\t14\t0.5\n"))
    assert(MarketSim.worldSetDraw("[]", "t", 5, 1L).isLeft)
    for (name, _) <- MarketSim.ReleaseSets do
      val draw = MarketSim.releaseSetText(name).map(MarketSim.worldSetDraw(_, name, 128, 1L))
      assertEquals(draw.flatMap(_.toOption).map(_.linesIterator.size), Some(129), name)
  }

  test("a carried set is the repository's file, and its name reads as the file does") {
    for (name, _) <- MarketSim.ReleaseSets do
      val file = java.nio.file.Path.of(s"test-data/worlds/$name.json")
      assume(java.nio.file.Files.exists(file), s"$file is not in this checkout")
      val text = String(java.nio.file.Files.readAllBytes(file), "UTF-8")
      assertEquals(MarketSim.releaseSetText(name), Some(text), s"$name: the carried set is not the file")
      assertEquals(MarketSim.worldSetArgs(name, 3), MarketSim.worldSetArgs(file.toString, 3))
    val unknown = refusal(MarketSim.worldSetArgs("0.0.0-nowhere", 0))
    assert(unknown.contains("names no set this binary carries"), unknown)
  }

  private def carriedFile(name: String): Option[String] =
    val file = java.nio.file.Path.of(s"test-data/worlds/$name")
    Option.when(java.nio.file.Files.exists(file))(String(java.nio.file.Files.readAllBytes(file), "UTF-8"))

  test("every carried set has its verdict table, the repository's file, a line a row under one header") {
    for (name, _) <- MarketSim.ReleaseSets do
      val text = MarketSim.releaseSetVerdict(name).getOrElse(fail(s"$name: a carried set has a verdict"))
      val rows = text.linesIterator.filterNot(_.startsWith("#")).toVector
      assert(rows(0).startsWith("row\trecord\t"), name)
      val cols = rows(0).split("\t", -1).length
      assert(rows.length > 100, name)
      assert(rows.forall(_.split("\t", -1).length == cols), name)
      carriedFile(s"$name.verdict.tsv").foreach(f => assert(f == text, s"$name: the carried verdict is not the file"))
  }

  /** A member row's placement columns: reads pooled, the share at the admission level or over it,
    * and the verdict. */
  private def placementStands(r: Vector[String]): Boolean =
    val at    = 9 + MarketSim.MemberMechanismColumns.length
    val reads = r(at).toInt
    val p     = r(at + 1).toDouble
    reads > 0 && p >= 0.10 && p <= 1.0 && r(at + 2) == "PASS"

  /** A member row's mechanism columns: at least the margin's fewest reads, the need `marginNeed` asks
    * at that many, the pooled need under it and over the normal tail's, and the closest clause clear
    * of both. */
  private def mechanismMarginClears(r: Vector[String]): Boolean =
    val reads = r(9).toInt
    val (sds, need, pooled, pooledNeed) = (r(11).toDouble, r(12).toDouble, r(13).toDouble, r(14).toDouble)
    reads >= MarketSim.MarginMinReads && math.abs(need - MarketSim.marginNeed(reads)) < 0.005 &&
      pooledNeed < need && pooledNeed > 2.575 && sds >= need && pooled >= pooledNeed && r(15) == "PASS"

  test("every carried set has its member table, the repository's file, every member under three quarters") {
    // and, where the table carries the mechanism margin and the placement, every member clear of
    // its need and placed
    for (name, _) <- MarketSim.ReleaseSets do
      val text = MarketSim.releaseSetMembers(name).getOrElse(fail(s"$name: a carried set has a member table"))
      val rows = text.linesIterator.filterNot(_.startsWith("#")).map(_.split("\t", -1).toVector).toVector
      val mechanism = rows(0).length > 9
      val placed = 9 + MarketSim.MemberMechanismColumns.length
      val cols = if mechanism then placed + MarketSim.MemberPlacementColumns.length else 9
      assert(rows(0)(0) == "member" && rows(0).length == cols, name)
      assert(rows(0)(8) == "verdict", name)
      assert(!mechanism || (rows(0).slice(9, placed) == MarketSim.MemberMechanismColumns &&
                            rows(0).drop(placed) == MarketSim.MemberPlacementColumns), name)
      assertEquals(mechanism, name.startsWith("0.26."), name)
      val set = MarketSim.releaseSetText(name).getOrElse(fail(name))
      assertEquals(rows.length - 1, set.split("\"world\": \\{", -1).length - 1, name)
      rows.tail.zipWithIndex.foreach { (r, k) =>
        assert(r.length == cols && r(0) == k.toString && r(8) == "PASS", s"$name $k")
        assert(r(7).toDouble < 0.75, s"$name $k")
        assert(!mechanism || mechanismMarginClears(r), s"$name $k")
        assert(!mechanism || placementStands(r), s"$name $k")
      }
      carriedFile(s"$name.members.tsv").foreach(f => assert(f == text, s"$name: the carried member table is not the file"))
  }

  test("a -worldsetrun world is the draw's line as a run") {
    val rest = Seq("-paths", "4", "-emit", "w{draw}-m{member}-s{seed}.tsv")
    val (head, a) = MarketSim.worldSetRunArgs("0.25.2-nasdaq", "7\t42\t8\t1.5", 3, rest)
    assertEquals(head, "world 7: member 42, seed 8")
    assertEquals(a, Vector("-worldset", "0.25.2-nasdaq", "-worldindex", "42", "-paths", "4",
                           "-emit", "w007-m42-s8.tsv", "-seed", "8"))
  }

  /** the value after flag `k` in a loader's flags */
  private def pair(f: Seq[String], k: String): Option[String] =
    f.indexOf(k) match
      case -1 => None
      case i  => f.lift(i + 1)

  /** the line of `body` that writes key `k` */
  private def at(body: Seq[String], k: String): Int =
    body.indexWhere(_.contains(s"\"$k\"")) match
      case -1 => fail(s"$k not written")
      case i  => i

  /** the optional keys a body leaves out, each of which the loader injects at its off value */
  private def absentOptional(body: Seq[String]): Int =
    MarketSim.OptionalWorldKeys.count((k, _) => !body.exists(_.contains(s"\"$k\"")))

  test("the row 65 probes are absent until on and load either way") {
    // THE ROW 65 PROBES' KEYS (`recessStep`, `recessSteps`): absent from every frozen world's
    // body, so no digest moves; written beside their mechanisms when on; a member without them
    // loads them off and a member with them loads them as written.
    val d = MarketSim.Defaults
    val body = MarketSim.worldJsonBody(d)
    assert(body.forall(l => !l.contains("\"recessStep\"") && !l.contains("\"recessSteps\"")))
    val off = MarketSim.worldSetArgs(memberFile(body), 0)
    assertEquals(pair(off, "-recessstep"), Some("0"))
    assertEquals(pair(off, "-recesssteps"), Some("0"))
    val on = d.copy(ext = d.ext.copy(recessStep = 0.5, recessSteps = 3.0))
    val b = MarketSim.worldJsonBody(on)
    assertEquals(at(b, "recessStep"), at(b, "recessTransient") + 1)
    assertEquals(at(b, "recessSteps"), at(b, "recessStep") + 1)
    assertNotEquals(MarketSim.worldDigest(on), MarketSim.worldDigest(d))
    val got = MarketSim.worldSetArgs(memberFile(b), 0)
    assertEquals(pair(got, "-recessstep"), Some(MarketSim.ef(0.5)))
    assertEquals(pair(got, "-recesssteps"), Some(MarketSim.ef(3.0)))
    assertEquals(got.length, (b.length + absentOptional(b)) * 2,
      "nothing injected but the optional keys the body leaves out")
  }

  test("the linear vol keys are absent until on and load either way") {
    // THE LINEAR VOL ANSWER'S KEYS (`declineVol`, `declineVolHalf`, `drawdownVol`): absent from
    // every frozen world's body, so no digest moves; written beside the vol response when on, the
    // half-life only away from 5 while `declineVol` is on; a member without them loads them off and
    // a member with them loads them as written.
    val d = MarketSim.Defaults
    val body = MarketSim.worldJsonBody(d)
    assert(body.forall(l => !l.contains("\"declineVol") && !l.contains("\"drawdownVol\"")))
    val off = MarketSim.worldSetArgs(memberFile(body), 0)
    assertEquals(pair(off, "-declinevol"), Some("0"))
    assertEquals(pair(off, "-declinevolhalf"), Some("5"))
    assertEquals(pair(off, "-drawdownvol"), Some("0"))
    val half = d.copy(ext = d.ext.copy(declineVolHalf = 9.0))
    assertEquals(MarketSim.worldJsonBody(half), body, "the half-life inert while declineVol is 0")
    val on = d.copy(ext = d.ext.copy(declineVol = 0.4, declineVolHalf = 9.0, drawdownVol = 2.0))
    val b = MarketSim.worldJsonBody(on)
    assertEquals(at(b, "declineVol"), at(b, "jumpResp") + 1)
    assertEquals(at(b, "declineVolHalf"), at(b, "declineVol") + 1)
    assertEquals(at(b, "drawdownVol"), at(b, "declineVolHalf") + 1)
    assertNotEquals(MarketSim.worldDigest(on), MarketSim.worldDigest(d))
    val got = MarketSim.worldSetArgs(memberFile(b), 0)
    assertEquals(pair(got, "-declinevol"), Some(MarketSim.ef(0.4)))
    assertEquals(pair(got, "-declinevolhalf"), Some(MarketSim.ef(9.0)))
    assertEquals(pair(got, "-drawdownvol"), Some(MarketSim.ef(2.0)))
    assertEquals(got.length, (b.length + absentOptional(b)) * 2,
      "nothing injected but the optional keys the body leaves out")
  }

  test("the attack key is unwritten while inert and loads either way") {
    // THE LINEAR VOL ANSWER'S ATTACK KEY (`declineVolAttack`): unwritten while both dials are off,
    // whatever its value, so an inert attack moves no body or digest; written after the dials when
    // one is on; a member without it loads it off and a member with it loads it as written.
    val d = MarketSim.Defaults
    val body = MarketSim.worldJsonBody(d)
    val off = MarketSim.worldSetArgs(memberFile(body), 0)
    assertEquals(pair(off, "-declinevolattack"), Some("0"))
    val inert = d.copy(ext = d.ext.copy(declineVolAttack = 0.8))
    assertEquals(MarketSim.worldJsonBody(inert), body, "the attack inert while both dials are off")
    val on = inert.copy(ext = inert.ext.copy(declineVol = 0.4, drawdownVol = 2.0))
    val b = MarketSim.worldJsonBody(on)
    assertEquals(at(b, "declineVolAttack"), at(b, "drawdownVol") + 1)
    val got = MarketSim.worldSetArgs(memberFile(b), 0)
    assertEquals(pair(got, "-declinevolattack"), Some(MarketSim.ef(0.8)))
    assertEquals(got.length, (b.length + absentOptional(b)) * 2,
      "nothing injected but the optional keys the body leaves out")
  }

  test("a carried set's digest is its file's text and nothing else") {
    // the same on every call, its own for every set, moved by one byte; `-worldsetverdict` prints
    // it as its first line, over the verdict table and the member table as carried, and
    // `-worldsetdigest` prints the same
    val digests = MarketSim.ReleaseSets.map { (name, _) =>
      val text = MarketSim.releaseSetText(name).getOrElse(fail(name))
      val d = MarketSim.releaseSetDigest(name).getOrElse(fail(s"$name: a carried set has a digest"))
      assertEquals(MarketSim.releaseSetDigest(name), Some(d), name)
      assertEquals(d, MarketSim.setFileDigest(text), name)
      assert(d.length == 16 && d.forall(c => c.isDigit || (c >= 'a' && c <= 'f')), name)
      assertNotEquals(d, MarketSim.setFileDigest(text.replaceFirst("\\{", "[")), name)
      assertNotEquals(d, MarketSim.setFileDigest(text + " "), name)
      val verdict = MarketSim.releaseSetVerdict(name).getOrElse(fail(name))
      val members = MarketSim.releaseSetMembers(name).getOrElse(fail(name))
      assertEquals(MarketSim.worldSetVerdictText(name), Some(s"# set file digest: $d\n$verdict$members"), name)
      assertEquals(MarketSim.worldSetDigestLine(name), Some(s"$name\t$d\n"), name)
      d
    }
    assertEquals(digests.distinct.length, digests.length)
    assertEquals(MarketSim.setFileDigest(""), "cbf29ce484222325")
    assertEquals(MarketSim.setFileDigest("a"), "af63dc4c8601ec8c")
    assert(MarketSim.releaseSetDigest("no such set").isEmpty)
    assert(MarketSim.worldSetVerdictText("no such set").isEmpty)
    assert(MarketSim.worldSetDigestLine("no such set").isEmpty)
  }

  test("a clause row is the clause and its clearance") {
    // the read's seed, the class, the gate, the clause, its reading, its interval and its
    // clearance, an absent bound as `inf`
    val c = MarketSim.GateClause("a gate", MarketSim.Clause.open("part", 1.25, 1.0, Double.PositiveInfinity),
                                 MarketSim.GateClass.Mechanism)
    assertEquals(MarketSim.clauseRow(7L, c), "7\tmechanism\ta gate\tpart\t1.25\t1\tinf\t0.25\n")
  }

  // THE VOLATILITY'S RESPONSE, THE SATELLITE'S BETA STATE AND THE MACRO MEMBERS' NOISE: the Rust
  // twin's `contract_tests` of the same names.

  private def recipeNamed(name: String): MarketSim.World =
    MarketSim.Recipes.find(_._1 == name).map(_._2).getOrElse(fail(s"no recipe $name"))

  /** a response mechanism's switch: its setter, its flag and the value set */
  private type Switch = (MarketSim.WorldExt => MarketSim.WorldExt, String, Double)

  /** the S&P recipe, the same with every response companion moved, and the five switches */
  private def responseWorlds: (MarketSim.World, MarketSim.World, Vector[Switch]) =
    val w = recipeNamed("0.25.2-sp500")
    val inert = w.copy(ext = w.ext.copy(volTrackHalf = 10.0, volTrackFall = 0.5, inflLinkLow = 2.0, eraHalf = 5.0,
                                        eraReact = 1.2, eraReactCap = 1.5))
    val on: Vector[Switch] = Vector(
      (_.copy(volTrack = 12.0), "-voltrack", 12.0), (_.copy(volRho = 0.9), "-volrho", 0.9),
      (_.copy(inflLink = 3.9), "-infllink", 3.9), (_.copy(eraSd = 0.33), "-erasd", 0.33),
      (_.copy(dayAfter = 0.19), "-dayafter", 0.19))
    (w, inert, on)

  test("the volatility's response is in the 0.26.0 recipes alone") {
    // all five in the 0.26 S&P recipes, the day-after response alone in `0.26.0-nasdaq`, off in every
    // other; `0.26.1-nasdaq` adds the tracking and the era
    for (n, w, _) <- MarketSim.Recipes do
      val sp = Set("0.26.0-sp500", "0.26.1-sp500").contains(n)
      val nq = n == "0.26.1-nasdaq"
      assert(Vector(w.ext.volTrack, w.ext.eraSd).forall(x => (x > 0.0) == (sp || nq)), n)
      assert(Vector(w.ext.volRho, w.ext.inflLink).forall(x => (x > 0.0) == sp), n)
      assertEquals(w.ext.dayAfter > 0.0, n.startsWith("0.26."), n)
  }

  test("the volatility's response is five optional mechanisms") {
    // companions inert while their mechanism is off; each mechanism on moves the path and the digest
    // and leaves the price level's own path alone, the inflation link alone moving nothing
    val (w, inert, switches) = responseWorlds
    val base = MarketSim.simulate(w, 3, MarketSim.DefaultSeed)
    assert(MarketSim.worldDomainRefusal(inert).isEmpty)
    assert(sameBits(base.price, MarketSim.simulate(inert, 3, MarketSim.DefaultSeed).price))
    assertEquals(MarketSim.worldJsonBody(w), MarketSim.worldJsonBody(inert))
    assertEquals(MarketSim.worldDigest(w), MarketSim.worldDigest(inert))
    val all = switches.foldLeft(inert) { case (acc, (set, flag, _)) =>
      val on = inert.copy(ext = set(inert.ext))
      assert(MarketSim.worldDomainRefusal(on).isEmpty, flag)
      assertNotEquals(MarketSim.worldDigest(on), MarketSim.worldDigest(w), flag)
      val q = MarketSim.simulate(on, 3, MarketSim.DefaultSeed)
      assert(q.price.forall(x => !x.isNaN && !x.isInfinite && x > 0.0), flag)
      assertEquals(sameBits(q.price, base.price), flag == "-infllink", flag)
      assert(sameBits(q.cpi, base.cpi), flag)
      acc.copy(ext = set(acc.ext))
    }
    val q = MarketSim.simulate(all, 30, MarketSim.DefaultSeed)
    assert(q.price.forall(x => !x.isNaN && !x.isInfinite && x > 0.0))
    val unlinked = all.copy(ext = all.ext.copy(inflLink = 0.0))
    assert(!sameBits(MarketSim.simulate(unlinked, 30, MarketSim.DefaultSeed).price, q.price))
  }

  test("the volatility's response keys load either way") {
    // a member without them loads them off, a member with them loads them as written; values
    // outside the domain are refused
    val (w, inert, switches) = responseWorlds
    val off = MarketSim.worldSetArgs(memberFile(MarketSim.worldJsonBody(w)), 0)
    val all = switches.foldLeft(inert)((acc, s) => acc.copy(ext = s._1(acc.ext)))
    switches.foreach((_, flag, _) => assertEquals(pair(off, flag), Some("0"), flag))
    val b = MarketSim.worldJsonBody(all)
    val got = MarketSim.worldSetArgs(memberFile(b), 0)
    assertEquals(got.length, (b.length + absentOptional(b)) * 2)
    val companions = Vector(("-voltrackhalf", 10.0), ("-voltrackfall", 0.5), ("-infllinklow", 2.0),
                            ("-erahalf", 5.0), ("-erareact", 1.2), ("-erareactcap", 1.5))
    for (flag, want) <- switches.map(s => (s._2, s._3)) ++ companions do
      assertEquals(pair(got, flag), Some(MarketSim.ef(want)), flag)
    val bad: Vector[MarketSim.WorldExt => MarketSim.WorldExt] = Vector(
      _.copy(volTrack = -0.1), _.copy(volTrackHalf = 0.0), _.copy(volTrackFall = -0.1), _.copy(volRho = 0.96),
      _.copy(inflLink = -1.0), _.copy(inflLinkLow = Double.NaN), _.copy(eraSd = -0.1), _.copy(eraHalf = 0.0),
      _.copy(eraReact = -0.1), _.copy(eraReactCap = 0.0), _.copy(dayAfter = -0.1))
    bad.foreach(f => assert(MarketSim.worldDomainRefusal(all.copy(ext = f(all.ext))).isDefined))
  }

  /** the Nasdaq recipe, which carries a satellite, with the beta state off */
  private def satelliteWorld: MarketSim.World =
    val w = recipeNamed("0.26.0-nasdaq")
    assert(w.satBeta > 0.0)
    w.copy(ext = w.ext.copy(satBetaSd = 0.0, satIdioBeta = 0.0))

  test("the satellite's beta state is optional and moves the satellite alone") {
    // in the 0.26.0 recipes alone, its half-life inert while it is off; on, the satellite's series
    // moves and the primary's price does not, to the bit
    for (n, w, _) <- MarketSim.Recipes do
      assertEquals(w.ext.satBetaSd > 0.0, n.startsWith("0.26."), n)
      assert(w.ext.satBetaHalf == 3.0, n)
    val w = satelliteWorld
    val base = MarketSim.simulate(w, 3, MarketSim.DefaultSeed)
    val inert = w.copy(ext = w.ext.copy(satBetaHalf = 7.0))
    val q0 = MarketSim.simulate(inert, 3, MarketSim.DefaultSeed)
    assert(sameBits(q0.price, base.price) && sameBits(q0.sat, base.sat))
    assertEquals(MarketSim.worldJsonBody(w), MarketSim.worldJsonBody(inert))
    assertEquals(MarketSim.worldDigest(w), MarketSim.worldDigest(inert))
    val on = w.copy(ext = w.ext.copy(satBetaSd = 0.195))
    assert(MarketSim.worldDomainRefusal(on).isEmpty)
    assertNotEquals(MarketSim.worldDigest(on), MarketSim.worldDigest(w))
    val q = MarketSim.simulate(on, 3, MarketSim.DefaultSeed)
    assert(sameBits(q.price, base.price))
    assert(!sameBits(q.sat, base.sat))
    assert(q.sat.forall(x => !x.isNaN && !x.isInfinite && x > 0.0))
    val slower = on.copy(ext = on.ext.copy(satBetaHalf = 7.0))
    assert(!sameBits(MarketSim.simulate(slower, 3, MarketSim.DefaultSeed).sat, q.sat))
  }

  test("the satellite residual's tie is optional and moves the satellite alone") {
    // in the 0.26.0 recipes alone, inert while the beta state is off; on, the satellite's series
    // moves and the primary's price does not, to the bit
    for (n, w, _) <- MarketSim.Recipes do assertEquals(w.ext.satIdioBeta > 0.0, n.startsWith("0.26."), n)
    val w = satelliteWorld
    val off = MarketSim.simulate(w, 3, MarketSim.DefaultSeed)
    val inert = w.copy(ext = w.ext.copy(satIdioBeta = 1.6))
    val q0 = MarketSim.simulate(inert, 3, MarketSim.DefaultSeed)
    assert(sameBits(q0.price, off.price) && sameBits(q0.sat, off.sat))
    assertEquals(MarketSim.worldJsonBody(w), MarketSim.worldJsonBody(inert))
    assertEquals(MarketSim.worldDigest(w), MarketSim.worldDigest(inert))
    val state = w.copy(ext = w.ext.copy(satBetaSd = 0.195))
    val base = MarketSim.simulate(state, 3, MarketSim.DefaultSeed)
    val on = state.copy(ext = state.ext.copy(satIdioBeta = 1.6))
    assert(MarketSim.worldDomainRefusal(on).isEmpty)
    assertNotEquals(MarketSim.worldDigest(on), MarketSim.worldDigest(state))
    val q = MarketSim.simulate(on, 3, MarketSim.DefaultSeed)
    assert(sameBits(q.price, base.price))
    assert(!sameBits(q.sat, base.sat))
    assert(q.sat.forall(x => !x.isNaN && !x.isInfinite && x > 0.0))
  }

  test("the satellite residual's tie key loads either way") {
    // written only while it and the beta state are on, after the beta state's keys; a member without
    // it loads it off, a member with it as written; a negative or NaN value is refused
    val state = satelliteWorld.copy(ext = satelliteWorld.ext.copy(satBetaSd = 0.195))
    val on = state.copy(ext = state.ext.copy(satIdioBeta = 1.6))
    val stateBody = MarketSim.worldJsonBody(state)
    assert(!stateBody.exists(_.contains("\"satIdioBeta\"")))
    val loaded = MarketSim.worldSetArgs(memberFile(stateBody), 0)
    assertEquals(pair(loaded, "-satidiobeta"), Some("0"))
    val b = MarketSim.worldJsonBody(on)
    assertEquals(at(b, "satIdioBeta"), at(b, "satBetaSd") + 1)
    val got = MarketSim.worldSetArgs(memberFile(b), 0)
    assertEquals(got.length, (b.length + absentOptional(b)) * 2)
    assertEquals(pair(got, "-satidiobeta"), Some(MarketSim.ef(1.6)))
    for bad <- Vector(-0.1, Double.NaN) do
      assert(MarketSim.worldDomainRefusal(on.copy(ext = on.ext.copy(satIdioBeta = bad))).isDefined)
  }

  test("the macro noise keys are optional and move their members alone") {
    // set in the 0.26.0 recipes alone; unset it reads the panel's constants; set, the spread or the
    // implied vol moves alone and the price does not, to the bit; inert and unwritten with the panel
    // off; values outside the domain are refused
    for (n, w, _) <- MarketSim.Recipes do
      assertEquals(w.ext.macroSpreadSd > 0.0, n.startsWith("0.26."), n)
      assertEquals(w.ext.macroIvolPhi > 0.0, n.startsWith("0.26."), n)
    val s0 = satelliteWorld
    val w = s0.copy(macroPanel = 1, ext = s0.ext.copy(macroSpreadSd = 0.0, macroIvolPhi = 0.0))
    val base = MarketSim.simulate(w, 3, MarketSim.DefaultSeed)
    val m = base.macroPanel.getOrElse(fail("a panel"))
    val spread = w.copy(ext = w.ext.copy(macroSpreadSd = 0.048))
    val q1 = MarketSim.simulate(spread, 3, MarketSim.DefaultSeed)
    val n1 = q1.macroPanel.getOrElse(fail("a panel"))
    assert(sameBits(q1.price, base.price) && sameBits(n1.ivol, m.ivol) && sameBits(n1.cond, m.cond) &&
           !sameBits(n1.spread, m.spread))
    val ivol = w.copy(ext = w.ext.copy(macroIvolPhi = 0.885))
    val q2 = MarketSim.simulate(ivol, 3, MarketSim.DefaultSeed)
    val n2 = q2.macroPanel.getOrElse(fail("a panel"))
    assert(sameBits(q2.price, base.price) && sameBits(n2.spread, m.spread) && sameBits(n2.cond, m.cond) &&
           !sameBits(n2.ivol, m.ivol))
    assertNotEquals(MarketSim.worldDigest(spread), MarketSim.worldDigest(w))
    assertNotEquals(MarketSim.worldDigest(ivol), MarketSim.worldDigest(w))
    val off = spread.copy(macroPanel = 0, ext = spread.ext.copy(macroIvolPhi = 0.885))
    val plain = w.copy(macroPanel = 0)
    assertEquals(MarketSim.worldJsonBody(off), MarketSim.worldJsonBody(plain))
    val bad: Vector[MarketSim.WorldExt => MarketSim.WorldExt] = Vector(
      _.copy(macroSpreadSd = -0.1), _.copy(macroSpreadSd = Double.NaN), _.copy(macroIvolPhi = 1.0),
      _.copy(macroIvolPhi = -0.1), _.copy(macroIvolPhi = Double.NaN))
    bad.foreach(f => assert(MarketSim.worldDomainRefusal(w.copy(ext = f(w.ext))).isDefined))
  }

  test("the macro noise keys load either way") {
    // written only while set, after the satellite's keys
    val s0 = satelliteWorld
    val w = s0.copy(macroPanel = 1, ext = s0.ext.copy(macroSpreadSd = 0.0, macroIvolPhi = 0.0))
    val unset = MarketSim.worldJsonBody(w)
    assert(!unset.exists(l => l.contains("\"macroSpreadSd\"") || l.contains("\"macroIvolPhi\"")))
    val loaded = MarketSim.worldSetArgs(memberFile(unset), 0)
    assertEquals(pair(loaded, "-macrospreadsd"), Some("0"))
    assertEquals(pair(loaded, "-macroivolphi"), Some("0"))
    val on = w.copy(ext = w.ext.copy(macroSpreadSd = 0.048, macroIvolPhi = 0.885))
    val b = MarketSim.worldJsonBody(on)
    assertEquals(at(b, "macroIvolPhi"), at(b, "macroSpreadSd") + 1)
    val got = MarketSim.worldSetArgs(memberFile(b), 0)
    assertEquals(got.length, (b.length + absentOptional(b)) * 2)
    assertEquals(pair(got, "-macrospreadsd"), Some(MarketSim.ef(0.048)))
    assertEquals(pair(got, "-macroivolphi"), Some(MarketSim.ef(0.885)))
  }

  test("the cond crowd key is optional and moves the conditions index alone") {
    // set in the 0.26.1 recipes alone; unset it reads the panel's constant; set, the conditions index
    // moves alone and the price does not, to the bit; inert and unwritten with the panel off; written
    // after the macro noise keys and loaded either way; values outside the domain are refused
    for (n, w, _) <- MarketSim.Recipes do assertEquals(w.ext.macroCondCrowd > 0.0, n.startsWith("0.26.1-"), n)
    val s0 = satelliteWorld
    val w = s0.copy(macroPanel = 1, ext = s0.ext.copy(macroCondCrowd = 0.0))
    val base = MarketSim.simulate(w, 3, MarketSim.DefaultSeed)
    val m = base.macroPanel.getOrElse(fail("a panel"))
    val on = w.copy(ext = w.ext.copy(macroCondCrowd = 120.0))
    val q = MarketSim.simulate(on, 3, MarketSim.DefaultSeed)
    val n = q.macroPanel.getOrElse(fail("a panel"))
    assert(sameBits(q.price, base.price) && sameBits(n.ivol, m.ivol) && sameBits(n.spread, m.spread) &&
           !sameBits(n.cond, m.cond))
    assertNotEquals(MarketSim.worldDigest(on), MarketSim.worldDigest(w))
    assertEquals(MarketSim.worldJsonBody(on.copy(macroPanel = 0)), MarketSim.worldJsonBody(w.copy(macroPanel = 0)))
    val unset = MarketSim.worldJsonBody(w)
    assert(!unset.exists(_.contains("\"macroCondCrowd\"")))
    assertEquals(pair(MarketSim.worldSetArgs(memberFile(unset), 0), "-macrocondcrowd"), Some("0"))
    val set = on.copy(ext = on.ext.copy(macroSpreadSd = 0.048, macroIvolPhi = 0.885))
    val b = MarketSim.worldJsonBody(set)
    assertEquals(at(b, "macroCondCrowd"), at(b, "macroIvolPhi") + 1)
    val got = MarketSim.worldSetArgs(memberFile(b), 0)
    assertEquals(got.length, (b.length + absentOptional(b)) * 2)
    assertEquals(pair(got, "-macrocondcrowd"), Some(MarketSim.ef(120.0)))
    for bad <- Vector(-0.1, Double.NaN) do
      assert(MarketSim.worldDomainRefusal(w.copy(ext = w.ext.copy(macroCondCrowd = bad))).isDefined)
  }

  /** a recipe with the gap's keys unset, the 0.26.0 S&P's */
  private def gaplessWorld: MarketSim.World = recipeNamed("0.26.0-sp500")

  test("the gap keys act by era") {
    // unset in every recipe but the 0.26.1 S&P's; the tilt moves a path's modern stretch alone and the
    // old era's gap moves the stretch before it; the saturation is inert and unwritten with the tilt
    // off.  The Rust twin's `the_gap_keys_act_by_era`.
    for (n, r, _) <- MarketSim.Recipes do
      val unset = r.ext.gapTilt == 0.0 && r.ext.gapTiltSat == 0.0 && r.ext.gapOld == 0.0
      assertEquals(unset, n != "0.26.1-sp500", n)
      assert(r.ext.gapModern == 0.0, n)
    val w = gaplessWorld
    val years = MarketSim.GapModernSessions / MarketSim.DaysPerYear + 10
    val base = MarketSim.simulate(w, years, MarketSim.DefaultSeed).price
    val old = base.length - MarketSim.GapModernSessions - 2
    def first(set: MarketSim.WorldExt => MarketSim.WorldExt): Option[Int] =
      val p = MarketSim.simulate(w.copy(ext = set(w.ext)), years, MarketSim.DefaultSeed).price
      p.indices.find(i => i < base.length && p(i) != base(i))
    assert(first(_.copy(gapTilt = 0.9)).exists(_ >= old))
    assertEquals(first(_.copy(gapTiltSat = 0.5)), None)
    assertEquals(MarketSim.worldJsonBody(w.copy(ext = w.ext.copy(gapTiltSat = 0.5))), MarketSim.worldJsonBody(w))
    assert(first(_.copy(gapOld = 0.5)).exists(_ < old))
    // the stretch as a key: a short one moves the tilt's start to it, one past the path's length leaves
    // the old era's gap nothing to act on, and alone it is inert and unwritten
    val late = base.length - 500 - 2
    assert(first(_.copy(gapTilt = 0.9, gapModern = 500.0)).exists(_ >= late))
    assertEquals(first(_.copy(gapOld = 0.5, gapModern = 1e9)), None)
    assertEquals(first(_.copy(gapModern = 500.0)), None)
    assertEquals(MarketSim.worldJsonBody(w.copy(ext = w.ext.copy(gapModern = 500.0))), MarketSim.worldJsonBody(w))
  }

  test("the gap keys are optional") {
    // written only while set, after `macroCondCrowd` in their order, and loaded either way; values
    // outside the domain are refused.  The Rust twin's `the_gap_keys_are_optional`.
    val w = gaplessWorld
    val unset = MarketSim.worldJsonBody(w)
    for k <- Vector("gapTilt", "gapTiltSat", "gapOld", "gapModern") do
      assert(!unset.exists(_.contains(s"\"$k\"")), k)
    assertEquals(pair(MarketSim.worldSetArgs(memberFile(unset), 0), "-gaptilt"), Some("0"))
    val on = w.copy(ext = w.ext.copy(gapTilt = 0.9, gapTiltSat = 0.3, gapOld = 0.8, gapModern = 5000.0))
    assertNotEquals(MarketSim.worldDigest(on), MarketSim.worldDigest(w))
    val b = MarketSim.worldJsonBody(on)
    val t = at(b, "gapTilt")
    assertEquals(at(b, "gapTiltSat"), t + 1)
    assertEquals(at(b, "gapOld"), t + 2)
    assertEquals(at(b, "gapModern"), t + 3)
    val got = MarketSim.worldSetArgs(memberFile(b), 0)
    assertEquals(got.length, (b.length + absentOptional(b)) * 2)
    assertEquals(pair(got, "-gaptilt"), Some(MarketSim.ef(0.9)))
    assertEquals(pair(got, "-gaptiltsat"), Some(MarketSim.ef(0.3)))
    assertEquals(pair(got, "-gapold"), Some(MarketSim.ef(0.8)))
    assertEquals(pair(got, "-gapmodern"), Some(MarketSim.ef(5000.0)))
    val bad: Vector[MarketSim.WorldExt => MarketSim.WorldExt] =
      Vector(_.copy(gapTilt = -0.1), _.copy(gapTiltSat = Double.NaN), _.copy(gapOld = -1.0),
             _.copy(gapModern = -1.0))
    bad.foreach(f => assert(MarketSim.worldDomainRefusal(w.copy(ext = f(w.ext))).isDefined))
  }

  test("the satellite's beta keys load either way") {
    // written only while on, after `dayAfter`; a member without them loads them off (0, 3), a member
    // with them as written; values outside the domain are refused, the half-life only while on
    val w = satelliteWorld
    val offBody = MarketSim.worldJsonBody(w)
    assert(!offBody.exists(l => l.contains("\"satBetaSd\"") || l.contains("\"satBetaHalf\"")))
    val off = MarketSim.worldSetArgs(memberFile(offBody), 0)
    assertEquals(pair(off, "-satbetasd"), Some("0"))
    assertEquals(pair(off, "-satbetahalf"), Some("3"))
    val on = w.copy(ext = w.ext.copy(satBetaSd = 0.195, satBetaHalf = 4.0))
    val b = MarketSim.worldJsonBody(on)
    val day = at(b, "dayAfter")
    assertEquals(at(b, "satBetaSd"), day + 1)
    assertEquals(at(b, "satBetaHalf"), day + 2)
    val got = MarketSim.worldSetArgs(memberFile(b), 0)
    assertEquals(got.length, (b.length + absentOptional(b)) * 2)
    assertEquals(pair(got, "-satbetasd"), Some(MarketSim.ef(0.195)))
    assertEquals(pair(got, "-satbetahalf"), Some(MarketSim.ef(4.0)))
    assert(MarketSim.worldDomainRefusal(w.copy(ext = w.ext.copy(satBetaHalf = 0.0))).isEmpty)
    val bad: Vector[MarketSim.WorldExt => MarketSim.WorldExt] = Vector(
      _.copy(satBetaSd = -0.1), _.copy(satBetaSd = Double.NaN), _.copy(satBetaHalf = 0.0),
      _.copy(satBetaHalf = -1.0), _.copy(satBetaHalf = Double.NaN))
    bad.foreach(f => assert(MarketSim.worldDomainRefusal(on.copy(ext = f(on.ext))).isDefined))
  }

  test("the implied vol's own premium levels the implied-vol member alone") {
    // off in every recipe but the 0.26 Nasdaq recipes, its key unwritten then; on, it scales the
    // implied-vol member by its ratio to the broad market's premium wherever the floor does not bind,
    // and moves the digest and nothing else; a negative value is refused
    for (n, w, _) <- MarketSim.Recipes do
      assertEquals(w.ext.ivolPremium > 0.0, Set("0.26.0-nasdaq", "0.26.1-nasdaq").contains(n), n)
    val off = MarketSim.Defaults.copy(macroPanel = 1)
    assert(!MarketSim.worldJsonBody(off).exists(_.contains("ivolPremium")))
    val on = off.copy(ext = off.ext.copy(ivolPremium = 0.9492))
    assert(MarketSim.worldDomainRefusal(on).isEmpty)
    assert(MarketSim.worldJsonBody(on).exists(_.contains("ivolPremium")))
    assertNotEquals(MarketSim.worldDigest(on), MarketSim.worldDigest(off))
    val (p, q) = (MarketSim.simulate(off, 30, MarketSim.DefaultSeed), MarketSim.simulate(on, 30, MarketSim.DefaultSeed))
    assert(sameBits(p.price, q.price), "the price path is untouched")
    val (m, n) = (p.macroPanel.getOrElse(fail("a panel")), q.macroPanel.getOrElse(fail("a panel")))
    assert(sameBits(m.spread, n.spread) && sameBits(m.cond, n.cond) && sameBits(m.slope, n.slope))
    val ratio = 0.9492 / MarketSim.MacroK.VrpMult
    val scaled = m.ivol.zip(n.ivol).count { (a, b) =>
      if b > MarketSim.MacroK.IvolFloor then
        assert(math.abs(b / a - ratio) < 1e-12, s"$a $b")
        true
      else
        assert(a * ratio <= MarketSim.MacroK.IvolFloor * (1.0 + 1e-12))
        false
    }
    assert(scaled > m.ivol.length / 2)
    assert(MarketSim.worldDomainRefusal(on.copy(ext = on.ext.copy(ivolPremium = -0.1))).isDefined)
  }

  test("no realism band edge sits inside a fidelity target's own noise for the same statistic") {
    // THE RECORD IS ADMISSIBLE BY DEFINITION.  A realism band answers "is this a market at all", so
    // an edge within the estimator's own noise of a FIDELITY target for the same statistic calls the
    // real market not a market on some share of seeds.  Kurtosis 4-30 against an S&P century of
    // 28.0 did exactly that, and was a third of a calibration search's rejections.
    //
    // A target's spread is its frozen `sdRel` -- ONE history's relative sd, from `-noise` -- and
    // `measure` reads these rows as a median over paths, so the median's spread is that over
    // sqrt(paths).  200 paths is the scoring ensemble those spreads are frozen against.
    val ScoringPaths = 200.0
    val K = 3.0
    // (distance from the target to the nearer edge, K of the median's own spreads)
    def room(band: (Double, Double), target: Double, sdRel: Double): (Double, Double) =
      (math.min(math.abs(target - band._1), math.abs(band._2 - target)),
       K * sdRel * math.abs(target) / math.sqrt(ScoringPaths))

    // The rule catches the band it was written for, so the assertions below can fail.
    val sp = MarketSim.SP500Anchors
    // the century's 28.0, the S&P target 4-30 was written against
    val (oldEdge, oldNeed) = room((4.0, 30.0), 28.0, sp.kurtSd)
    assert(oldEdge < oldNeed, f"4-30 should violate: $oldEdge%.3f vs $oldNeed%.3f")

    Vector(MarketSim.SP500Anchors, MarketSim.NasdaqAnchors).foreach { a =>
      Vector(
        ("equity vol", MarketSim.RealismVol,     a.vol,     a.volSd),
        ("kurtosis",   MarketSim.RealismKurt,    a.kurt,    a.kurtSd),
        ("clustering", MarketSim.RealismAc1,     a.ac1,     a.ac1Sd),
        ("crash rate", MarketSim.RealismCrashes, a.crashes, a.crashesSd)
      ).foreach { (name, band, target, sdRel) =>
        val (edge, need) = room(band, target, sdRel)
        assert(edge >= need,
          f"${a.name} $name: the band ${band._1}-${band._2} sits $edge%.3f from the target " +
          f"$target, inside $K%.0f of its own spreads ($need%.3f)")
      }
    }
  }

  // ---- the speedups must not move a bit --------------------------------------------------------
  // `trailingRank` and the percentiles were rewritten for speed.  Each is checked here against the
  // algorithm it replaced, on inputs built to break a sorted-window or primitive-sort shortcut:
  // NaN, both zeros, both infinities, long runs of ties, and windows wider than the series.  The
  // comparison is on raw bits, so -0.0 against 0.0 and one NaN against another both count.

  private def rescanRank(x: Array[Double], win: Int): Array[Double] =
    Array.tabulate(x.length) { i =>
      if i < win - 1 then Double.NaN
      else
        var c = 0; var k = i - win + 1
        while k <= i do
          if x(k) <= x(i) then c += 1
          k += 1
        c.toDouble / win
    }

  private def adversarial(seed: Long, n: Int): Array[Double] =
    val rng = new scala.util.Random(seed)
    val specials = Array(Double.NaN, 0.0, -0.0, Double.PositiveInfinity, Double.NegativeInfinity,
                         1.0, -1.0, 1e-300, -1e-300)
    Array.fill(n) {
      rng.nextInt(10) match
        case 0 | 1 => specials(rng.nextInt(specials.length))
        case 2 | 3 => (rng.nextInt(5) - 2).toDouble          // heavy ties
        case _     => rng.nextGaussian()
    }

  private def sameBits(a: Array[Double], b: Array[Double]): Boolean =
    a.length == b.length && a.indices.forall(i =>
      java.lang.Double.doubleToRawLongBits(a(i)) == java.lang.Double.doubleToRawLongBits(b(i)) ||
      (a(i).isNaN && b(i).isNaN))

  test("trailingRank's sorted window reads exactly what the rescan read") {
    for
      seed <- 1L to 40L
      n    <- Seq(0, 1, 5, 51, 300)
      win  <- Seq(1, 2, 3, 7, 52, 252, 400)
    do
      val x = adversarial(seed * 7919L + n, n)
      assert(sameBits(MarketSim.trailingRank(x, win), rescanRank(x, win)),
             s"seed $seed n $n win $win: ${x.mkString(",")}")
  }

  test("the primitive percentiles read exactly what the boxed sort read") {
    def boxed(v: Seq[Double], q: Double): Double =
      val f = v.filter(_.isFinite)
      if f.isEmpty then Double.NaN else f.sorted.apply(math.min((f.size * q).toInt, f.size - 1))
    for
      seed <- 1L to 60L
      n    <- Seq(0, 1, 2, 9, 100, 2001)
      q    <- Seq(0.0, 0.1, 0.5, 0.9, 0.999, 1.0)
    do
      val x = adversarial(seed * 104729L + n, n)
      val want = boxed(x.toIndexedSeq, q)
      val got  = MarketSim.pctile(x.toIndexedSeq, q)
      val viaSorted = MarketSim.pctileOf(MarketSim.finiteSorted(x), q)
      assert(java.lang.Double.doubleToRawLongBits(got) == java.lang.Double.doubleToRawLongBits(want) ||
             (got.isNaN && want.isNaN), s"pctile seed $seed n $n q $q: $got vs $want")
      assert(java.lang.Double.doubleToRawLongBits(viaSorted) == java.lang.Double.doubleToRawLongBits(want) ||
             (viaSorted.isNaN && want.isNaN), s"pctileOf seed $seed n $n q $q: $viaSorted vs $want")
  }

  test("the verdict world runs every channel at the anchor set's dials over an untouched primary") {
    // the anchor sets' channel dials ARE the channel recipes' (the verdict grades a world's
    // derived series at exactly the dials the shipped channel worlds run), the verdict world of a
    // channels-off world is that world with every channel at them and its primary untouched, a
    // channel the caller turned on keeps the caller's dials, a null panel is graded as a real one,
    // and the basket is the caller's alone
    val sp = MarketSim.namedWorld("0.24.5-sp500").get._1
    val nq = MarketSim.namedWorld("0.24.5-nasdaq-basket").get._1
    // the published 0.24.5 channel worlds keep the satellite's beta and tail drop they were
    // verified at (1.2, none); the anchor sets' moved at 0.25.0 (item 62 B), which the 0.25.0
    // recipes carry with the long bond's cut of the beta state (item 62 A)
    assertEquals(MarketSim.ChannelDials.of(sp), MarketSim.SP500Anchors.channelDials.copy(satBeta = 1.2, satTailDrop = 0.0))
    // the published Nasdaq channel world keeps the volume dial it was verified at; the anchor
    // set's moved to QQQ's at 0.25.0, which `0.25.0-nasdaq` carries
    assertEquals(MarketSim.ChannelDials.of(nq),
                 MarketSim.NasdaqAnchors.channelDials.copy(volIdio = 0.34, satBeta = 1.2, satTailDrop = 0.0))
    assertEquals(MarketSim.namedWorld("0.25.0-nasdaq").get._1.volIdio, MarketSim.NasdaqAnchors.channelDials.volIdio)
    for (name, a) <- Vector(("0.25.0-sp500", MarketSim.SP500Anchors), ("0.25.0-nasdaq", MarketSim.NasdaqAnchors)) do
      val r = MarketSim.namedWorld(name).get._1
      assertEquals(r.satBeta, a.channelDials.satBeta, name)
      assertEquals(r.ext.satTailDrop, a.channelDials.satTailDrop, name)
      assertEquals(r.ext.bondBetaCut, MarketSim.BondBetaCut0250, name)
    val d  = MarketSim.Defaults
    val vw = MarketSim.verdictWorld(MarketSim.SP500Anchors, d)
    assertEquals(MarketSim.ChannelDials.of(vw), MarketSim.Sp500ChannelDials)
    val c = MarketSim.ChannelDials.of(d)
    assertEquals(vw.copy(satBeta = c.satBeta, satIdio = c.satIdio, satCycleSd = c.satCycleSd, satDriftHalf = c.satDriftHalf, satLevelHalf = c.satLevelHalf, rangeScale = c.rangeScale,
                         rangeDown = c.rangeDown, volIdio = c.volIdio, overnight = c.overnight,
                         divYield = c.divYield,
                         sectors = c.sectors, sectorIdio = c.sectorIdio, sectorDriftSd = c.sectorDriftSd,
                         sectorDriftHalf = c.sectorDriftHalf, macroPanel = c.macroPanel, bond10 = d.bond10,
                         ext = vw.ext.copy(tips = d.ext.tips, satTailDrop = d.ext.satTailDrop)), d)
    assertEquals(vw.bond10, MarketSim.VerdictBond10, "the verdict runs the 10-year leg")
    assertEquals(vw.ext.tips, MarketSim.VerdictTips, "and the TIPS leg")
    assertEquals(MarketSim.ChannelDials.of(MarketSim.verdictWorld(MarketSim.NasdaqAnchors, d)),
                 MarketSim.NasdaqChannelDials)
    val w = d.copy(satBeta = 1.5, satIdio = 0.5, macroPanel = 1, macroNull = 1)
    val v = MarketSim.verdictWorld(MarketSim.SP500Anchors, w)
    assert(v.satBeta == 1.5 && v.satIdio == 0.5 && v.macroNull == 0 && v.basket == 0,
           "a channel the caller turned on keeps its dials; the rest are anchored but the basket")
    // the channel recipe's verdict world is the recipe itself, but for the 10-year leg
    val vsp = MarketSim.verdictWorld(MarketSim.SP500Anchors, sp)
    assertEquals(vsp.bond10, MarketSim.VerdictBond10)
    assertEquals(vsp.ext.tips, MarketSim.VerdictTips)
    assertEquals(vsp.copy(bond10 = sp.bond10, ext = vsp.ext.copy(tips = sp.ext.tips)), sp)
  }

  test("the boom regime is absent at zero and releases inherit that") {
    // absent at rate 0 bit for bit whatever its other dials read, engages at a rate on a
    // century of paths, and every release predates it
    val off  = MarketSim.Defaults
    val off2 = off.copy(boomSize = 9.9, boomLen = 0.1)
    val a = MarketSim.simulate(off, 4, MarketSim.DefaultSeed)
    val b = MarketSim.simulate(off2, 4, MarketSim.DefaultSeed)
    assert(a.price.sameElements(b.price), "at rate 0 the boom's other dials must be inert, bit for bit")
    val onW = MarketSim.namedWorld("0.24.4-nasdaq").get._1.copy(boomRate = 2.0, boomSize = 1.0, boomLen = 2.5)
    val on = MarketSim.simPaths(onW, 4, 100, MarketSim.DefaultSeed)
    assert(on.map(_.booms).sum > 0, "two booms a century must strike within four centuries at this seed")
    assert(MarketSim.Releases.forall((_, w) => math.abs(w.boomRate) < 1e-12),
           "every release predates the boom regime and inherits rate 0")
  }

  // The drift regime's spread and the boom's fade: every release holds the values that were
  // literals before they were dials, a world without the spread draws the same streams, and a
  // slower fade leaves the path alone until the first boom's build ends.
  test("the drift spread and the boom's fade are the old literals by default") {
    for (name, w, _) <- MarketSim.Recipes if MarketSim.recipeVersion(name) < "0.24.5" do
      assert(w.driftSd == 0.04 && w.boomFade == 1.0,
             s"$name predates the dials and holds the literals they replaced")
    val w = MarketSim.namedWorld("0.24.4-nasdaq").get._1.copy(boomRate = 2.0, boomSize = 1.0, boomLen = 2.5)
    val base = MarketSim.simulate(w, 100, MarketSim.DefaultSeed)
    val flat = MarketSim.simulate(w.copy(driftSd = 0.0), 100, MarketSim.DefaultSeed)
    assert(base.booms > 0 && flat.booms == base.booms, "the spread moves no other stream")
    assert(!flat.price.sameElements(base.price), "a world without the spread is another world")
    val slow = MarketSim.simulate(w.copy(boomFade = 6.0), 100, MarketSim.DefaultSeed)
    val first = slow.price.indices.find(i => slow.price(i) != base.price(i))
    assert(first.exists(_ > (2.5 * MarketSim.DaysPerYear).toInt),
           s"the fade acts after a build, never before one (first difference at session $first)")
  }

  // The deleveraging: absent at rate 0 whatever its other dials read, bit for bit; on, it moves the
  // path, and with a calm no path reaches before an episode may start it moves nothing, so its
  // draws disturb no other stream; the Nasdaq recipe carries it and every release predates it.
  test("the deleveraging is absent at zero and waits for the calm it is given") {
    val off = MarketSim.Defaults
    val a = MarketSim.simulate(off, 30, MarketSim.DefaultSeed)
    val b = MarketSim.simulate(off.copy(delevSize = 0.9, delevLen = 0.5), 30, MarketSim.DefaultSeed)
    assert(a.price.sameElements(b.price), "at rate 0 the deleveraging's other dials must be inert, bit for bit")
    val base = MarketSim.namedWorld("0.24.4-nasdaq").get._1
    val on   = base.copy(delevRate = 2.0, delevFrom = 0.0, delevSize = 0.3, delevLen = 0.05)
    val p0 = MarketSim.simulate(base, 60, MarketSim.DefaultSeed)
    assert(!MarketSim.simulate(on, 60, MarketSim.DefaultSeed).price.sameElements(p0.price),
           "at rate 2 with no calm required the deleveraging moves the path")
    assert(MarketSim.simulate(on.copy(delevFrom = 1000.0), 60, MarketSim.DefaultSeed).price.sameElements(p0.price),
           "a calm no path reaches starts nothing and draws from no other stream")
    assert(MarketSim.namedWorld("0.24.5-nasdaq").get._1.delevRate > 0.0, "the Nasdaq recipe carries the deleveraging")
  }

  // The seven dials of items 32-34's forms are absent at their off values bit for bit whatever
  // their companions read, and every release predates them.
  test("the rate and recession forms are absent when off and releases inherit that") {
    val off  = MarketSim.Defaults
    val off2 = off.copy(recessSize = 9.9, recessLen = 0.1, recessRecover = 0.9, recessNews = 5.0, recessVol = 0.7)
    val a = MarketSim.simulate(off, 4, MarketSim.DefaultSeed)
    val b = MarketSim.simulate(off2, 4, MarketSim.DefaultSeed)
    assert(a.price.sameElements(b.price), "at rate 0 the recession's other dials must be inert, bit for bit")
    for (name, w) <- MarketSim.Releases do
      assert(w.floorhold == 0.0 && w.recessRate == 0.0 && w.recessNews == 1.0 && w.recessVol == 0.0 &&
             w.regimeDrift == 0.0 && w.spreadDd == 0.0 && w.disasterAnticipate == 0.0 &&
             w.disasterOvershoot == 0.0 && w.volPull == 0.0 &&
             w.discountLag == 0.0 && w.delevRate == 0.0,
             s"$name predates the forms and inherits their off values")
  }

  // The floor holds: on the shipped recipe at a 3% mean with the record's cut size, the hold
  // turns flicker at the floor into spells of years, and at 0 the paths are the shipped ones.
  test("the floor hold turns flicker into spells") {
    val w    = MarketSim.namedWorld("0.24.4-nasdaq").get._1.copy(rateMean = 0.03, easing = 0.08)
    val base = MarketSim.simPaths(w, 4, 60, MarketSim.DefaultSeed)
    val held = MarketSim.simPaths(w.copy(floorhold = 0.05), 4, 60, MarketSim.DefaultSeed)
    def longest(paths: Vector[MarketSim.Path]): Int =
      paths.map { p =>
        val (best, _) = p.rate.foldLeft((0, 0)) { case ((b, run), r) =>
          if r < MarketSim.RateFloor then (math.max(b, run + 1), run + 1) else (b, 0)
        }
        best
      }.max
    val (lb, lh) = (longest(base), longest(held))
    assert(lh > 2 * MarketSim.DaysPerYear && lh > lb,
           s"the held world's longest floor spell ($lh sessions) must exceed two years and the unheld world's ($lb)")
  }

  // The shadow rate: on the floor hold's test world the rule's rate carried below zero joins
  // stays -- fewer start and the longest is longer -- and the published rate is never negative.
  test("the shadow rate joins the floor's stays") {
    val w = MarketSim.namedWorld("0.24.4-nasdaq").get._1.copy(rateMean = 0.03, easing = 0.08, floorhold = 0.05)
    def read(w: MarketSim.World): (Double, Double) =
      val paths = MarketSim.simPaths(w, 4, 60, MarketSim.DefaultSeed)
      assert(paths.forall(_.rate.forall(_ >= 0.0)), "the published rate is the rule's positive part")
      paths.map(p => MarketSim.rateStayReadings(p.rate)).foldLeft((0.0, 0.0)) { case ((n, best), r) =>
        (n + r(0), math.max(best, r(1)))
      }
    val (staysOff, longOff) = read(w)
    val (staysOn, longOn)   = read(w.copy(ext = w.ext.copy(floorShadow = 0.02)))
    assert(staysOn < staysOff && longOn > longOff,
           s"the shadow's stays ($staysOn a century over the paths, longest $longOn y) against the clamp's ($staysOff, $longOff y)")
  }

  // A recession follows stress: on the recipe with the form on, the first session the fundamental
  // leaves the off world's comes after a drawdown, and paths run recessions.
  test("the recession follows a drawdown") {
    val base = MarketSim.namedWorld("0.24.4-nasdaq").get._1
    val on   = base.copy(recessRate = 2.0, recessSize = 0.5, recessLen = 1.5)
    val a = MarketSim.simPaths(base, 4, 60, MarketSim.DefaultSeed)
    val b = MarketSim.simPaths(on, 4, 60, MarketSim.DefaultSeed)
    assert(b.map(_.recessions).sum > 0, "two a year per unit stress must start a recession within four 60-year paths")
    // the first path whose divergence falls after its burn-in (a recession begun in the burn-in
    // diverges at session 0, which says nothing about what preceded it)
    val judged = a.zip(b).collectFirst {
      case (pa, pb) if pa.fundamental(0) == pb.fundamental(0) &&
                       (1 until pa.fundamental.length).exists(i => pa.fundamental(i) != pb.fundamental(i)) =>
        val k = (1 until pa.fundamental.length).find(i => pa.fundamental(i) != pb.fundamental(i)).get
        val peak = pb.price.take(k).max
        (k, pb.price(k - 1) < peak)
    }
    judged.foreach((k, inDrawdown) => assert(inDrawdown, s"the first divergence (session $k) must sit inside a drawdown"))
  }

  test("the default's placement rows cover every channel and the macro panel") {
    val a    = MarketSim.SP500Anchors
    val vw   = MarketSim.verdictWorld(a, MarketSim.Defaults)
    val sims = MarketSim.simPaths(vw, 8, 40, MarketSim.DefaultSeed)
    val st   = MarketSim.measure(sims, 40)
    val rows = MarketSim.historyRows(a, st, sims, 40, 8, MarketSim.DefaultSeed, vw)
    val gates = MarketSim.gateChecks(a, st)
    for name <- Seq("satellite corr", "satellite crash ratio", "bar range vs cc vol", "bar volume sd",
                    MarketSim.DividendRow, "bar overnight share", "macro cond build-up",
                    "sector momentum 12-1 / xs sd") do
      val row = rows.find(_.name == name).getOrElse(fail(s"the default's verdict has no `$name` row"))
      assert(row.record.isDefined, s"`$name` is graded on the S&P")
      assert(!gates.exists(_._1.startsWith(name)), s"`$name` is a placement row, not a gate")
    assert(st.basket.isEmpty && !gates.exists(_._1.startsWith("basket")), "the basket grades only against a client's ruler")
  }

  test("each direct extreme reading is what measure reads on that path") {
    // The extreme rows skip `measure` per path; this holds each direct reading to the full path bit
    // for bit, on horizons short enough that some paths have no episode (the NaN arm).
    for
      (w, spec) <- Seq(MarketSim.Defaults -> "sp500", MarketSim.namedWorld("0.24.3-nasdaq").get._1 -> "nasdaq")
      years     <- Seq(2, 8, 40)
    do
      val a    = MarketSim.anchorsNamed(spec)
      val sims = MarketSim.simPaths(w, 6, years, 20260813L + years)
      // a row the set reports rather than grades is no fit target of it
      for nm <- MarketSim.ExtremeTargets if a.multiYear.isDefined || !MarketSim.MultiYearRows.contains(nm) do
        val get = MarketSim.fitTargets(a).find(_._1 == nm).getOrElse(fail(s"$nm is not a fidelity target"))._2
        for p <- sims; direct <- MarketSim.extremeReading(nm, p) do
          val full = get(MarketSim.measure(Vector(p), years))
          assert(java.lang.Double.doubleToRawLongBits(direct) == java.lang.Double.doubleToRawLongBits(full) ||
                 (direct.isNaN && full.isNaN), s"$nm at ${years}y: direct $direct against measure's $full")
  }

  test("the event labels find nested declines and ignore a dip") {
    val lp = Array.newBuilder[Double]
    for i <- 0 until 800 do lp += i * 0.001
    for i <- 1 to 100 do lp += 0.799 - i * 0.004
    for i <- 1 to 300 do lp += 0.399 + i * 0.001
    for i <- 1 to 50 do lp += 0.699 - i * 0.005
    for i <- 1 to 200 do lp += 0.449 + i * 0.001
    val series = lp.result()
    val rows = MarketSim.episodeRows(series, Array.fill(series.length)(0.02), None)
    assertEquals(rows.length, 2)
    assertEquals((rows(0).peak, rows(0).trough, rows(0).regain), (799, 899, None))
    assert(math.abs(rows(0).depth - 0.40) < 1e-9)
    assert(math.abs(rows(0).runUp3y.get - 0.756) < 1e-9)
    assert(math.abs(rows(0).worstSession + 0.004) < 1e-12)
    assert(math.abs(rows(0).worst20 + 0.08) < 1e-9)
    assertEquals((rows(1).peak, rows(1).trough, rows(1).regain), (1199, 1249, None))
    assert(math.abs(rows(1).depth - 0.25) < 1e-9)
    assert(rows(1).spreadRise.isEmpty)
    val dip = series.take(800) ++ (1 to 50).map(i => 0.799 - i * 0.002)
    assert(MarketSim.episodeRows(dip, Array.fill(dip.length)(0.0), None).isEmpty)
  }

  // THE PERFECT WITHDRAWAL RATE of buy-and-hold on the default world's 40-year path at seed
  // 20260813 (the `-emit` fixture's path: price 15.205607 at its first session, 480 month ends)
  // reads what an independent implementation of the same definition read off the emitted file:
  // 287 starts, 7.8060 at the first, minimum 2.3736, p10 3.8441, median 8.6133, 33 starts under
  // 4%.  The rule layer on a hand exposure: all cash reads the cash leg's own compounding, a
  // switch pays the turnover once.
  test("the perfect withdrawal rate reads what an independent implementation read") {
    val p = MarketSim.simPaths(MarketSim.Defaults, 1, 40, 20260813L).head
    assert(math.abs(p.price(0) - 15.205607) < 5e-7, s"the fixture's path: ${p.price(0)}")
    val ends = MarketSim.monthEnds(p.price.length)
    assertEquals(ends.length, 480)
    val e = Array.fill(p.price.length)(1.0)
    val starts = MarketSim.pwrStarts(p, e, 0.001, ends)
    assertEquals(starts.length, 287)
    val sorted = starts.sorted
    for (got, want) <- Vector((starts(0), 7.8060), (sorted(0), 2.3736), (sorted(28), 3.8441), (sorted(143), 8.6133)) do
      assert(math.abs(got - want) < 5e-5, s"$got vs $want")
    val st = MarketSim.pwrStats(p, e, 0.001, ends)
    assertEquals(st(0), sorted(28))
    assertEqualsDouble(st(1), 33.0 / 287.0 * 100.0, 1e-9, s"under ${st(1)}")
    // all cash: month t earns the cash leg alone, whatever the cost
    val cashOnly = MarketSim.pwrMonthlyReturns(p, Array.fill(p.price.length)(0.0), 0.001, ends)
    val (a, b) = (ends(5), ends(6))
    var s = 0.0
    for i <- a + 1 to b do s += p.rate(i) / MarketSim.DaysPerYear
    assertEquals(cashOnly(5), MarketSim.expDet(s) - 1.0)
    // a switch from cash to equity at the end of month 6 pays the turnover in month 7
    val sw = Array.tabulate(p.price.length)(i => if i >= ends(6) then 1.0 else 0.0)
    val gross = MarketSim.pwrMonthlyReturns(p, sw, 0.0, ends)
    val net   = MarketSim.pwrMonthlyReturns(p, sw, 0.001, ends)
    assertEquals(gross(5), net(5))
    assert(math.abs((gross(6) - net(6)) - 0.001) < 1e-15, s"${gross(6)} ${net(6)}")
    assertEquals(gross(6), p.price(ends(7)) / p.price(ends(6)) - 1.0)
    assert(MarketSim.pwrStats(p, e, 0.001, ends.take(100)).forall(_.isNaN))
  }

  // THE MONTHLY FORMS on the fixture path: the 12-month return-sign arm reads p10 4.7030 and
  // minimum 3.4778, the 10-month moving-average arm 3.2428 and 2.5021, an independent
  // implementation's values to four decimals; the cadence combinator holds a rule's month-end
  // exposure through the month; the severity curve's arm is the combined rule.
  test("the monthly forms read what an independent implementation read") {
    val p = MarketSim.simPaths(MarketSim.Defaults, 1, 40, 20260813L).head
    val ind = new MarketSim.Indicators(p.price, p.rate)
    val ends = MarketSim.monthEnds(p.price.length)
    for (nm, p10, min) <- Vector(("sign 12m vs cash, monthly", 4.7030, 3.4778), ("SMA 10m, monthly", 3.2428, 2.5021)) do
      val e = MarketSim.ruleNamed(nm).expose(ind)
      val sorted = MarketSim.pwrStarts(p, e, 0.001, ends).sorted
      assert(math.abs(sorted(28) - p10) < 5e-5, s"$nm p10 ${sorted(28)}")
      assert(math.abs(sorted(0) - min) < 5e-5, s"$nm min ${sorted(0)}")
    val daily = MarketSim.ruleNamed("trend 200d, floor 0%").expose(ind)
    val held  = MarketSim.ruleNamed("trend 200d, floor 0%, monthly").expose(ind)
    for t <- ends.indices do
      val to = if t + 1 < ends.length then ends(t + 1) else held.length
      assert((ends(t) until to).forall(k => held(k) == daily(ends(t))), s"month $t")
    assert((0 until ends(0)).forall(k => held(k) == daily(k)))
    assert(held.indices.exists(k => held(k) != daily(k)), "the cadence changes something")
    assertEquals(MarketSim.Rules(MarketSim.SeverityArmIdx).name, "volatility + trend 200d, floor 0%")
  }

  // THE SECTOR CHANNEL: off is bit-identical and carries no legs, every frozen world and every
  // recipe but the channel ones keeps it off, the legs read their own streams only, the betas
  // centre exactly, and a pinned path's legs and readings are the Rust twin's to the bit.
  test("the sector channel is off bit-identically and a pinned path reads the same in both twins") {
    def anchored(w: MarketSim.World): MarketSim.World =
      val d = MarketSim.Sp500ChannelDials
      w.copy(sectors = d.sectors, sectorIdio = d.sectorIdio, sectorDriftSd = d.sectorDriftSd,
             sectorDriftHalf = d.sectorDriftHalf)
    val off = MarketSim.simulate(MarketSim.Defaults, 3, MarketSim.DefaultSeed)
    val on  = MarketSim.simulate(anchored(MarketSim.Defaults), 3, MarketSim.DefaultSeed)
    assert(off.sectors.isEmpty)
    assertEquals(on.sectors.length, 10)
    assert(on.price.sameElements(off.price) && on.rate.sameElements(off.rate), "the legs are observational")
    for (v, w) <- MarketSim.Releases do assert(w.sectors == 0, s"release $v")
    for (n, w, _) <- MarketSim.Recipes do
      assertEquals(w.sectors > 0,
                   Set("0.24.5-sp500", "0.24.5-nasdaq-basket", "0.24.6-nasdaq-basket", "0.24.6-sp500", "0.25.0-sp500",
                       "0.25.1-sp500", "0.25.2-sp500", "0.26.0-sp500", "0.26.1-sp500").contains(n),
                   s"recipe $n")
    val chans = MarketSim.Defaults.copy(satBeta = 1.2, satIdio = 0.77, basket = 8, basketBeta = 1.56,
                                        basketSector = 1.1, basketIdio = 0.9, basketGaps = 6.0)
    val a = MarketSim.simulate(chans, 3, MarketSim.DefaultSeed)
    val b = MarketSim.simulate(chans.copy(sectors = 10, sectorIdio = 0.7, sectorDriftSd = 0.25, sectorDriftHalf = 2.0),
                               3, MarketSim.DefaultSeed)
    assert(a.sat.sameElements(b.sat) && a.names.zip(b.names).forall((x, y) => x.sameElements(y)),
      "the legs read their own streams only")
    val rng = new NumPyRNG(7L)
    val betas = MarketSim.sectorBetas(chans.copy(sectors = 10), true, rng)
    assertEqualsDouble(betas.sum / 10, 1.0, 1e-12)
    assertEquals(MarketSim.sectorBetas(chans.copy(sectors = 1), true, rng).toVector, Vector(1.0))
    // `sector_channel_tests` pins these same values; a change here is a change there
    val p = MarketSim.simPaths(anchored(MarketSim.Defaults), 1, 60, 20260930L).head
    val n = p.sectors(0).length
    assertEqualsDouble(p.sectors(0)(n - 1), 9.960537272916381, 1e-12)
    assertEqualsDouble(p.sectors(9)(n - 1), 11.539547582776594, 1e-12)
    val r = MarketSim.sectorPathStats(p)
    val pin = Vector(0.0014085396498249839, 1.299046091786327, 0.5445544554455446, -0.0014208105245330713,
                     0.0003268813818895542, 0.032956768827154925, 0.04827272313455245, 0.5189365640280487,
                     0.5799641777405685, 0.06818807996209246)
    for (got, want) <- r.zip(pin) do assertEqualsDouble(got, want, 1e-12, s"$got vs $want")
  }

  // The sector rows at the verdict horizon on a small ensemble: the S&P recipe's typical history
  // reads the record's correlation rows within the old ruler's tolerance (its primary carries no
  // 12-month trend, so the trend rows are not held), the Nasdaq's are read and not graded, and
  // the mechanism row orders the three correlations.
  test("the anchored sector legs read the record's correlations and the mechanism row discriminates") {
    val a    = MarketSim.SP500Anchors
    val sp   = MarketSim.namedWorld("0.24.5-sp500").get._1
    val sims = MarketSim.simPaths(sp, 8, 100, MarketSim.DefaultSeed)
    val st   = MarketSim.measure(sims, 100)
    val sec  = st.sector.getOrElse(fail("no sector readings with the channel on"))
    val gates = MarketSim.gateChecks(a, st).filter(_._1.startsWith("sector "))
    assertEquals(gates.map(_._3), Vector(MarketSim.GateClass.Mechanism), "the mechanism row alone is a gate")
    val rows = MarketSim.historyRows(a, st, sims, 100, 8, MarketSim.DefaultSeed, sp)
    def mid(name: String): (Double, Double) =
      val r = rows.find(_.name == name).getOrElse(fail(s"no $name row"))
      (r.reads.sorted.apply(r.reads.size / 2), r.record.getOrElse(fail(s"$name ungraded")))
    for (name, tol) <- Vector(("sector xs sd / market sd", 0.10), ("sector pair corr", 0.10),
                              ("sector pair corr worst decile", 0.15), ("sector pair corr middle decile", 0.15)) do
      val (m, rec) = mid(name)
      assert(math.abs(m - rec) < tol, s"$name: typical history $m, record $rec")
    assert(sec.pairCorrMid < sec.pairCorrWorst && sec.pairCorrWorst < sec.pairCorr)
    val nq    = MarketSim.namedWorld("0.24.5-nasdaq-basket").get._1
    val simsN = MarketSim.simPaths(nq, 8, 100, MarketSim.DefaultSeed + 1)
    val stN   = MarketSim.measure(simsN, 100)
    val rowsN = MarketSim.historyRows(MarketSim.NasdaqAnchors, stN, simsN, 100, 8, MarketSim.DefaultSeed + 1, nq)
    val secN  = rowsN.filter(_.name.startsWith("sector "))
    // the share counts' three rows are absent while `sectorFlow` is off
    assertEquals(secN.map(_.name).toSet, MarketSim.SectorRows.take(MarketSim.SectorRows.length - 3).toSet)
    assert(secN.forall(_.record.isEmpty), "the Nasdaq reads the S&P's industries ungraded")
  }
