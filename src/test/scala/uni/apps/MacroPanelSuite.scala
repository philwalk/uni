package uni.apps

import munit.FunSuite
import uni.*

/**
 * The macro panel: nine observables derived from the model's own state after the price loop,
 * so `price` keeps its meaning and the dial is bit-identical off.  The bands are MEASURED numbers
 * re-derived from the checked-in fixture.  The Rust twin carries the same checks in
 * `macro_panel_tests`, against the same file.
 */
class MacroPanelSuite extends FunSuite:

  val Fixture = "test-data/equity-anchors/macro-2026-09-06.tsv"

  def rows(path: String): Vector[Vector[String]] =
    val p = path.asPath
    if !p.exists then Vector.empty
    else p.lines.toVector
      .filterNot(l => l.startsWith("#") || l.startsWith("set\t") || l.trim.isEmpty)
      .map(_.split('\t').toVector)

  def value(rs: Vector[Vector[String]], set: String, series: String, member: String, stat: String): Double =
    rs.find(r => r(0) == set && r(1) == series && r(2) == member && r(3) == stat)
      .getOrElse(fail(s"fixture row [$set $series $member $stat] missing"))(6).toDouble

  // The warnings as defined: top-decile runs closer than a quarter are one warning, a warning with a
  // 20% peak by a quarter after its end is a hit and one without a false alarm, one whose horizon
  // runs past the path is not counted, and the all-clear sessions are the quarter after each end.
  test("the warnings merge close runs, count false alarms, and read the all-clear quarter") {
    val top = (100 until 150) ++ (160 until 200) ++ (400 until 420) ++ (570 to 580)
    val held = Array.tabulate(600)(t => if top.contains(t) then 0.95 else 0.5)
    val sp = Vector(MarketSim.DdSpan(231, 250, 300, -0.25, false))
    assertEquals(MarketSim.warningCounts(held, sp), (2, 1, 30, 126))
  }

  test("off is bit-identical and carries no columns; every frozen release and pre-0.24.0 recipe is off") {
    val off = MarketSim.simulate(MarketSim.Defaults, 3, MarketSim.DefaultSeed)
    val on  = MarketSim.simulate(MarketSim.Defaults.copy(macroPanel = 1), 3, MarketSim.DefaultSeed)
    assert(off.macroPanel.isEmpty)
    assert(on.price.sameElements(off.price) && on.fundamental.sameElements(off.fundamental) &&
           on.bond.sameElements(off.bond) && on.rate.sameElements(off.rate),
      "the panel must reach no price")
    for (v, w) <- MarketSim.Releases do assertEquals(w.macroPanel, 0, s"release $v")
    for (n, w, _) <- MarketSim.Recipes if MarketSim.recipeVersion(n) < "0.24" do assertEquals(w.macroPanel, 0, s"recipe $n")
    assertEquals(MarketSim.Defaults.macroPanel, 0, "the shipped default emits no macro columns")
  }

  test("the leverage cycle is off in every pre-0.24.0 release and recipe, and 0 reproduces 0.23.1 bit for bit") {
    // 0.24.0 is the release that ADOPTED the cycle, so its frozen row carries it
    for (v, w) <- MarketSim.Releases if v < "0.24.0" do assertEquals(w.levGain, 0.0, s"release $v")
    for (n, w, _) <- MarketSim.Recipes if MarketSim.recipeVersion(n) < "0.24" do assertEquals(w.levGain, 0.0, s"recipe $n")
    assert(MarketSim.Defaults.levGain > 0.0, "the shipped default runs the leverage cycle")
    // the dial off at 0.23.1's dials IS 0.23.1's world: the stock still runs (draw-free for the
    // price, its stream is its own) and the multiplier stays exactly 1.0
    val frozen = MarketSim.releaseWorld("0.23.1").getOrElse(fail("0.23.1 must resolve"))
    // against 0.24.0's world, not today's: 0.24.1 moved the vol response's dials on top
    val w2400  = MarketSim.releaseWorld("0.24.0").getOrElse(fail("0.24.0 must resolve"))
    val off    = w2400.copy(levGain = 0.0, stress = frozen.stress, jumpVar = frozen.jumpVar,
                            jumpSkew = frozen.jumpSkew, leverage = frozen.leverage,
                            volPersist = frozen.volPersist, fundVol = frozen.fundVol)
    assertEquals(off, frozen, "0.24.0 moved levGain and the six dials re-solved around it, nothing else")
    val a = MarketSim.simulate(frozen, 3, MarketSim.DefaultSeed)
    val b = MarketSim.simulate(off.copy(macroPanel = 1), 3, MarketSim.DefaultSeed)
    assert(a.price.sameElements(b.price) && a.bond.sameElements(b.bond), "levGain 0 must leave the price bit-identical")
  }

  test("on, the nine members span the path in their counterparts' units, and the slope consumes no draw") {
    val w = MarketSim.Defaults.copy(macroPanel = 1)
    // a century: an inversion needs an inflation regime tight enough to invert, which a short
    // path can miss (the ensemble inverts 0.13 of sessions, in spells of ~480)
    val p = MarketSim.simulate(w, 100, MarketSim.DefaultSeed)
    val m = p.macroPanel.getOrElse(fail("no panel with the dial on"))
    for j <- 0 to 8 do assertEquals(m.member(j).length, p.price.length, MarketSim.MacroK.Columns(j))
    // the two draw-free levels: the 10-year is the slope's long leg, so the two move together
    // in sign of change, and the credit ratio is the borrowing stock in percent, never negative
    assert(m.yield10.forall(_.isFinite) && m.credit.forall(_ >= 0.0))
    assert(MarketSim.pctile(m.yield10.toIndexedSeq, 0.5) > 1.0 && MarketSim.pctile(m.yield10.toIndexedSeq, 0.5) < 12.0)
    assert(m.spread.forall(_ >= MarketSim.MacroK.SpreadFloor), "a credit spread is floored, never negative")
    assert(m.ivol.forall(_ >= MarketSim.MacroK.IvolFloor), "an implied vol is floored, never negative")
    assert(m.slope.exists(_ < 0.0) && m.slope.exists(_ > 0.0), "the curve both inverts and steepens")
    // The slope is an expectation of the rate process, so it is the same function of the same
    // states whatever the measurement stream drew: the other members move with the seed's
    // panel stream, the slope only with the price loop's.
    val q = MarketSim.simulate(w, 100, MarketSim.DefaultSeed + 1)
    assert(!q.macroPanel.get.spread.sameElements(m.spread), "the spread reads its own stream")
    assert(q.macroPanel.get.slope.zip(q.rate).forall((s, r) => s.isFinite && r.isFinite))
    // the measured values hold their counterparts' scale: percentage points, a raw index, %
    assert(MarketSim.pctile(m.spread.toIndexedSeq, 0.5) > 0.5 && MarketSim.pctile(m.spread.toIndexedSeq, 0.5) < 6.0)
    assert(MarketSim.pctile(m.ivol.toIndexedSeq, 0.5) > 5.0 && MarketSim.pctile(m.ivol.toIndexedSeq, 0.5) < 60.0)
    // THE POLICY RATE is a published target, not the loop's rate: never negative, an exact
    // multiple of the step (0.25 is binary-exact, so `%` is exact too), and it moves only at a
    // meeting -- the burn-in is dropped whole, so the phase survives it
    assert(m.policy.forall(x => x >= 0.0 && x % MarketSim.MacroK.PolicyStep == 0.0),
      "the published rate is a non-negative multiple of the step")
    val moved = (1 until m.policy.length).filter(i => m.policy(i) != m.policy(i - 1))
    assert(moved.forall(i => (i + MarketSim.BurnIn) % MarketSim.MacroK.PolicyMeeting == 0),
      "the rate changes only at a meeting")
    assert(moved.nonEmpty, "a century of policy is not one held rate")
  }

  test("the published rate sits on the record's scale, and reads the loop's own rate") {
    val rs = rows(Fixture)
    assume(rs.nonEmpty, s"$Fixture absent")
    val w = MarketSim.Defaults.copy(macroPanel = 1)
    val p = MarketSim.simulate(w, 100, MarketSim.DefaultSeed)
    val m = p.macroPanel.getOrElse(fail("no panel with the dial on"))
    // the record's DFF, 1990-2026 on weekdays: a model century's median overnight rate has to
    // land inside it, or the panel's rate map is off its counterpart's scale
    val lo = value(rs, "shared", "DFF", "policy", "lvl10")
    val hi = value(rs, "shared", "DFF", "policy", "lvl90")
    val med = MarketSim.pctile(m.policy.toIndexedSeq, 0.5)
    assert(med > lo && med < hi, s"published rate median $med outside the record's [$lo, $hi]")
    // it is the LOOP's rate, published: never more than half a step from it at a meeting
    for i <- m.policy.indices if (i + MarketSim.BurnIn) % MarketSim.MacroK.PolicyMeeting == 0 do
      assert(math.abs(m.policy(i) - 100.0 * p.rate(i)) <= MarketSim.MacroK.PolicyStep / 2.0,
        s"session $i: published ${m.policy(i)} against the loop's ${100.0 * p.rate(i)}")
  }

  test("the policy rate's upper tail is the record's: an inflation regime's target is capped") {
    val rs = rows(Fixture)
    assume(rs.nonEmpty, s"$Fixture absent")
    val w = MarketSim.Defaults.copy(macroPanel = 1)
    // eight centuries: the tail is a 0.1% event on the record, and a century holds one or two
    // inflation regimes that reach the cap
    val ps  = MarketSim.simPaths(w, 8, 100, MarketSim.DefaultSeed)
    val pol = ps.flatMap(_.macroPanel.getOrElse(fail("no panel with the dial on")).policy)
    val gt20    = pol.count(_ > 20.0).toDouble / pol.size
    val recGt20 = value(rs, "shared", "DFF", "policy", "shareGt20")
    val recMax  = value(rs, "shared", "DFF", "policy", "max")
    // the record's share is one 1980-81 spike in seventy-two years; uncapped, the model put
    // fifteen times as much there
    assert(gt20 <= 3.0 * recGt20, f"share above 20%%: $gt20%.4f against the record's $recGt20%.4f")
    // the ceiling is rateMean + InflCap and the rate's own noise carries the spike, never past the
    // record's maximum by more than that noise reaches
    assert(pol.max <= recMax + 3.0, f"policy rate reached ${pol.max}%.2f against the record's $recMax%.2f")
    // no path holds 20% for a year: the record's longest run above it is four sessions
    val longest = ps.map { p =>
      p.macroPanel.get.policy.foldLeft((0, 0)) { case ((best, cur), x) =>
        val c = if x > 20.0 then cur + 1 else 0
        (math.max(best, c), c)
      }._1
    }.max
    assert(longest <= 252, s"a path held the rate above 20% for $longest sessions")
  }

  test("the credit ratio is a slow stock of its own, and the two levels reproduce it") {
    val rs = rows(Fixture)
    assume(rs.nonEmpty, s"$Fixture absent")
    val w = MarketSim.Defaults.copy(macroPanel = 1)
    val p = MarketSim.simulate(w, 100, MarketSim.DefaultSeed)
    val m = p.macroPanel.getOrElse(fail("no panel with the dial on"))
    // THE SPLIT: a consumer that divides the two levels gets the ratio column back.  The levels
    // are indices, so only their ratio is meaningful -- and it is, to the columns' own rounding.
    val worst = m.credit.indices.map(i => math.abs(100.0 * m.bank(i) / m.output(i) - m.credit(i))).max
    assert(worst < 1e-6, s"credit / output does not reproduce the ratio: $worst")
    assert(m.output.forall(_ > 0.0) && m.bank.forall(_ > 0.0), "levels are positive")
    assert(m.output.head == MarketSim.MacroK.OutBase, s"the index base is the first emitted session: ${m.output.head}")
    assert(m.output.last > m.output.head, "output grows over a century")
    // A STOCK OF ITS OWN, not the leverage cycle: that oscillator turned every four years and its
    // level read -0.40 at two years.  Against the record DETRENDED (the window's secular rise is
    // no stationary stock's), the ratio's own persistence is what the fixture carries.
    val wk = m.credit.grouped(5).map(_.head).toArray
    def ac(x: Array[Double], k: Int) = MarketSim.levelAutocorr(x, k)
    assert(ac(wk, 104) > 0.1, s"a four-year oscillator reads below zero at two years: ${ac(wk, 104)}")
    val rec52 = value(rs, "shared", "TOTBKCR/GDP", "credit", "ac52d")
    assert(math.abs(ac(wk, 52) - rec52) < 0.25, s"ratio ac52 ${ac(wk, 52)} against the record's detrended $rec52")
    // the level sits on the record's scale, and the ratio is bounded by construction
    val med = MarketSim.pctile(m.credit.toIndexedSeq, 0.5)
    assert(med > 40.0 && med < 75.0, s"ratio median $med")
    assert(m.credit.forall(x => x > 0.0 && x < MarketSim.MacroK.CreditMax * 1.5), "the ratio stays bounded")
  }

  test("the readings exist only when the panel ran, and read as the ruler's statistics") {
    val off = MarketSim.measure(MarketSim.simPaths(MarketSim.Defaults, 4, 30, MarketSim.DefaultSeed), 30)
    assert(off.macroPanel.isEmpty)
    val on  = MarketSim.measure(MarketSim.simPaths(MarketSim.Defaults.copy(macroPanel = 1), 4, 30, MarketSim.DefaultSeed), 30)
    val ms  = on.macroPanel.getOrElse(fail("no readings with the dial on"))
    assert(ms.episodes > 0)
    for (m, j) <- ms.members.zipWithIndex do
      val nm = MarketSim.MacroK.Columns(j)
      assert(m.warn >= 0.0 && m.warn <= 1.0, s"$nm warn ${m.warn}")
      assert(m.warnFired >= 0.0 && m.warnFired <= 1.0, s"$nm fired ${m.warnFired}")
      assert(m.ac1 > 0.9 && m.ac1 <= 1.0, s"$nm ac1 ${m.ac1}: a level series, not a return series")
      assert(m.r2fwd60 >= 0.0 && m.r2fwd60 <= 1.0, s"$nm r2 ${m.r2fwd60}")
      assert(m.lvl10 <= m.lvl50 && m.lvl50 <= m.lvl90, s"$nm levels")
    assert(ms.invShare >= 0.0 && ms.invShare <= 1.0)
    assert(ms.vrp.isFinite && ms.r2rv >= 0.0 && ms.r2rv <= 1.0)
  }

  test("the placement rows' records are the fixture's: the shape rows shared, the index-relative rows per set") {
    val rs = rows(Fixture)
    assume(rs.nonEmpty, s"$Fixture absent")
    def at4(x: Double) = math.round(x * 10000.0) / 10000.0
    val refs = Vector(("sp500", "CRSP"), ("sp500", "SPY"), ("nasdaq", "NDX"), ("nasdaq", "QQQ"))
    // the mechanism's two constants, each engaged clear of the null panel: every reference's
    // build-up and quarter-horizon 20% hazard clear of them
    assert(refs.forall((s, r) => value(rs, s, s"NFCILEVERAGE/$r", "cond", "prepeak20_63") > 0.8),
      "the record's leverage index builds before every reference's peaks")
    val hz = refs.map((s, r) => value(rs, s, s"NFCILEVERAGE/$r", "cond", "hazard20_63"))
    assert(hz.forall(h => h > 1.4 && h > MarketSim.MacroBands.HazardNull) && hz.max > 2.5,
      "leverage concentrates the big peaks on every reference")
    assert(refs.count((s, r) => value(rs, s, s"NFCILEVERAGE/$r", "cond", "lag20_63") < 0.0) >= 3)
    // the placement rows' records: the shape rows are US-wide, the index-relative rows read the
    // set's own index (CRSP for the S&P, QQQ for the Nasdaq and NDX for its conditions lag)
    val measured = Set("spread", "slope", "cond", "ivol")
    for (set, a, ref) <- Vector(("sp500", MarketSim.SP500Anchors, "CRSP"), ("nasdaq", MarketSim.NasdaqAnchors, "QQQ")) do
      val rec = MarketSim.macroPlacementRows(a).map(r => r._1 -> r._4).toMap
      assertEqualsDouble(rec("macro inversion share"), at4(value(rs, "shared", "T10Y2Y", "slope", "invShare")), 1e-12)
      // the vol premium against the set's own index: VIX over QQQ's forward realized vol for the Nasdaq
      val vrp = if set == "nasdaq" then value(rs, set, s"VIXCLS/$ref", "ivol", "vrp")
                else value(rs, "shared", "VIXCLS/CRSP", "ivol", "vrp")
      assertEqualsDouble(rec("macro vol premium"), at4(vrp), 1e-12)
      assertEqualsDouble(rec("macro spread persistence"), at4(value(rs, "shared", "BAA10Y", "spread", "ac20")), 1e-12)
      assertEqualsDouble(rec("macro cond persistence"), at4(value(rs, "shared", "NFCILEVERAGE", "cond", "ac4")), 1e-12)
      assertEqualsDouble(rec("macro ivol persistence"), at4(value(rs, "shared", "VIXCLS", "ivol", "ac20")), 1e-12)
      val r2s = rs.filter(r => r(0) == set && r(1).endsWith(s"/$ref") && r(3) == "r2fwd60" && measured(r(2))).map(_(6).toDouble)
      assert(r2s.nonEmpty, s"$set: no r2fwd60 rows on $ref")
      assertEqualsDouble(rec("macro oracle bound r2"), at4(r2s.max), 1e-12, s"$set oracle")
      assertEqualsDouble(rec("macro spread lag"), at4(value(rs, set, s"BAA10Y/$ref", "spread", "lag20_63")), 1e-12, s"$set spread lag")
      val lagRef = if set == "nasdaq" then "NDX" else ref
      assertEqualsDouble(rec("macro cond lag"), at4(value(rs, set, s"NFCILEVERAGE/$lagRef", "cond", "lag20_63")), 1e-12, s"$set cond lag")
      assertEqualsDouble(rec("macro cond build-up"), at4(value(rs, set, s"NFCILEVERAGE/$ref", "cond", "prepeak20_63")), 1e-12, s"$set build-up")
      assertEqualsDouble(rec("macro cond hazard"), at4(value(rs, set, s"NFCILEVERAGE/$ref", "cond", "hazard20_63")), 1e-12, s"$set hazard")
  }

  test("the null panel is a sibling path's: the same price, a decoupled panel, and no macro rows") {
    val w   = MarketSim.Defaults.copy(macroPanel = 1)
    val own = MarketSim.simulate(w, 20, MarketSim.DefaultSeed)
    val nul = MarketSim.simulate(w.copy(macroNull = 1), 20, MarketSim.DefaultSeed)
    assert(nul.price.sameElements(own.price) && nul.rate.sameElements(own.rate), "the null reaches no price")
    assert(!nul.macroPanel.get.spread.sameElements(own.macroPanel.get.spread), "a sibling's panel, not this path's")
    assert(nul.macroPanel.get.sibling && !own.macroPanel.get.sibling)
    // the sibling IS another path of this world, at seed ^ NullSeed: its own panel, verbatim
    val sib = MarketSim.simulate(w, 20, MarketSim.DefaultSeed ^ MarketSim.MacroK.NullSeed)
    assert(nul.macroPanel.get.spread.sameElements(sib.macroPanel.get.spread) &&
           nul.macroPanel.get.ivol.sameElements(sib.macroPanel.get.ivol))
    // 20 x 100, not 4 x 30: the pre-peak rank is a median over 20% EPISODES, and a handful of
    // paths yields a handful of episodes -- at 4 x 30 the null reads 0.87 where it converges to
    // 0.55 by twelve paths.  The same ensemble lesson the vol-response statistics carry.
    val st = MarketSim.measure(MarketSim.simPaths(w.copy(macroNull = 1), 20, 100, MarketSim.DefaultSeed), 100)
    assert(st.macroPanel.exists(_.sibling))
    // the panel's rows all start "macro <member>"; "macro disasters ..." is the disaster channel's
    val panelRow = (n: String) => n.startsWith("macro ") && !n.startsWith("macro disasters")
    assert(!MarketSim.gateChecks(MarketSim.SP500Anchors, st).exists(r => panelRow(r._1)),
      "a null panel grades nothing")
    // a decoupled conditions index reads its unconditional level before a peak
    assert(st.macroPanel.get.members(2).prePeak < 0.65, s"null pre-peak rank ${st.macroPanel.get.members(2).prePeak}")
    val ownSt = MarketSim.measure(MarketSim.simPaths(w, 4, 30, MarketSim.DefaultSeed), 30)
    val ownRows = MarketSim.gateChecks(MarketSim.SP500Anchors, ownSt).filter(r => panelRow(r._1))
    assert(ownRows.size == 2 && ownRows.forall(_._3 == MarketSim.GateClass.Mechanism),
      "the path's own panel carries its two mechanism rows; its levels and lags are placement rows")
    for (v, w0) <- MarketSim.Releases do assertEquals(w0.macroNull, 0, s"release $v")
    for (n, w0, _) <- MarketSim.Recipes do assertEquals(w0.macroNull, 0, s"recipe $n")
  }

  test("the episode spans the warning share reads are ddEpisodes' own") {
    val p  = MarketSim.simulate(MarketSim.Defaults, 20, MarketSim.DefaultSeed)
    val ep = MarketSim.ddEpisodes(p.price, 0.20)
    val sp = MarketSim.ddSpans(p.price, 0.20)
    assertEquals(ep.size, sp.size)
    for (e, s) <- ep.zip(sp) do
      assertEqualsDouble(e.depth, s.depth, 0.0)
      assertEquals(e.decline, s.trough - s.lo + 1)
      assertEquals(e.underwater, s.hi - s.lo + 1)
  }
