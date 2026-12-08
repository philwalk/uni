package uni.apps

import munit.FunSuite
import uni.*

/** THE LEDGER ROWS (`LedgerRows`, `ledgerrows-2026-12-07.tsv`): the shipped records are the
  * fixture's, and the state profile's reader places spikes by their state.  The Rust twin carries
  * the same checks in `ledger_row_tests`, against the same file. */
class LedgerRowsSuite extends FunSuite:

  /** Empty where the fixture is absent, which is a skip and not a failure: the artifact ships
    * without `test-data/`, so a source-tarball build must not fail here. */
  def fixture(name: String): Vector[Vector[String]] =
    val p = s"test-data/equity-anchors/$name".asPath
    if !p.exists then Vector.empty
    else p.lines.toVector
      .filterNot(l => l.startsWith("#") || l.trim.isEmpty)
      .map(_.split("\t", -1).toVector)

  def bits(x: Double): Long = java.lang.Double.doubleToRawLongBits(x)

  test("the shipped records are the fixture's") {
    val rows = fixture("ledgerrows-2026-12-07.tsv")
    assume(rows.nonEmpty, "fixture not present in this tree (source tarball?)")
    val head = rows.head
    def col(name: String): Int =
      val i = head.indexOf(name)
      assert(i >= 0, s"column $name")
      i
    val (ri, ci, li, hi) = (col("record"), col("jointC"), col("jointLo"), col("jointHi"))
    for set <- Vector("nasdaq", "sp500") do
      val rec  = MarketSim.ledgerRecords(MarketSim.anchorsNamed(set)).getOrElse(fail(s"$set has no ledger records"))
      val mine = rows.filter(_(0) == set)
      assertEquals(mine.length, MarketSim.LedgerRows.length, set)
      for (r, k) <- mine.zipWithIndex do
        def num(i: Int): Double = r(i).toDouble
        assertEquals(r(1), MarketSim.LedgerRows(k), s"$set: row order")
        assertEquals(bits(rec.record(k)), bits(num(ri)), s"$set ${r(1)}")
        val banded = Vector(2, 4, 6, 9).exists(f => MarketSim.LedgerFamilies(f).contains(k))
        assertEquals(rec.bands.exists(_.name == MarketSim.LedgerRows(k)), banded,
          s"$set ${r(1)}: the coupling, the innovation and level, the state profile and the reversion are the banded rows")
        rec.bands.find(_.name == MarketSim.LedgerRows(k)).foreach { b =>
          assertEquals(bits(b.record), bits(num(ri)))
          b.q.zipWithIndex.foreach((q, j) => assertEquals(bits(q), bits(num(ri + 1 + j)), s"$set ${r(1)} p$j"))
          assertEquals(bits(b.jointC), bits(num(ci)))
          assertEquals((bits(b.joint._1), bits(b.joint._2)), (bits(num(li)), bits(num(hi))))
        }
  }

  /** The built series both definition tests read. */
  private def builtSeries: Array[Double] =
    Array.tabulate(3000) { i =>
      val x = i.toDouble
      0.01 * math.sin(x * 0.37) * (1.0 + 0.5 * math.sin(x * 0.011)) + 0.002 * math.cos(x * 1.3) -
        (if i % 397 == 0 then 0.03 else 0.0)
    }

  // The autocorrelation by lag against an independent reading of the same definitions on a built
  // series, no reading on a series under a year, and the modern response read on each path's last
  // sessions.
  test("the autocorrelation by lag reads its definitions") {
    val r    = builtSeries
    val got  = MarketSim.ledgerShapeOf(r)
    val want = Vector(0.24388399068648076, -0.2036564308353906, 0.43283279413920545)
    got.zip(want).foreach((g, w) => assert(math.abs(g - w) < 1e-9, s"$got"))
    assert(MarketSim.ledgerShapeOf(r.take(200)).forall(_.isNaN))
    val a   = MarketSim.anchorsNamed("sp500")
    val rec = MarketSim.ledgerRecords(a).getOrElse(fail("records"))
    val w   = MarketSim.namedWorld("0.25.0-sp500").getOrElse(fail("recipe"))._1
    val sims = MarketSim.simPaths(MarketSim.verdictWorld(a, w), 2, 100, 11)
    val h    = MarketSim.ledgerHistories(a, sims)
    for (p, j) <- sims.zipWithIndex do
      val rp    = MarketSim.dailyReturns(p.price)
      val wantM = MarketSim.ledgerResponseOf(rp.drop(rp.length - rec.lag1Sessions))
      for k <- 0 until 3 do
        val row = h(MarketSim.LedgerModernRows + k)
        assertEquals(row.horizon, 27)
        assertEquals(bits(row.reads(j)), bits(wantM(k)), row.name)
        assert(h(MarketSim.LedgerShapeRows + k).reads(j).isFinite)
  }

  // The volatility's step against an independent reading of its definition on a built series, no
  // reading on a series under a year, and its rows read on each path's window and last sessions.
  test("the volatility step reads its definition") {
    val r    = builtSeries
    val got  = MarketSim.ledgerStepOf(r)
    val want = Vector(-0.01408670779672716, -0.263642971125111)
    got.zip(want).foreach((g, w) => assert(math.abs(g - w) < 1e-9, s"$got"))
    assert(MarketSim.ledgerStepOf(r.take(200)).forall(_.isNaN))
    val a   = MarketSim.anchorsNamed("sp500")
    val rec = MarketSim.ledgerRecords(a).getOrElse(fail("records"))
    val w   = MarketSim.namedWorld("0.25.0-sp500").getOrElse(fail("recipe"))._1
    val sims = MarketSim.simPaths(MarketSim.verdictWorld(a, w), 2, 100, 11)
    val h    = MarketSim.ledgerHistories(a, sims)
    for (p, j) <- sims.zipWithIndex do
      val rp    = MarketSim.dailyReturns(p.price)
      val wantM = MarketSim.ledgerStepOf(rp.drop(rp.length - rec.lag1Sessions))
      for k <- 0 until 2 do
        val row = h(MarketSim.LedgerStepModernRows + k)
        assertEquals(row.horizon, 27)
        assertEquals(bits(row.reads(j)), bits(wantM(k)), row.name)
        assert(h(MarketSim.LedgerStepRows + k).reads(j).isFinite)
  }

  // The volatility's response against an independent reading of the same definitions on a built
  // series, and no reading on a series too short for its warm-up.
  test("the volatility's response reads its definitions") {
    val r    = builtSeries
    val got  = MarketSim.ledgerResponseOf(r)
    val want = Vector(0.42371790629013834, 0.7605868777599429, 0.023201454326446228)
    got.zip(want).foreach((g, w) => assert(math.abs(g - w) < 1e-7, s"$got"))
    assert(MarketSim.ledgerResponseOf(r.take(300)).forall(_.isNaN))
  }

  // The downside gap is the falling sessions' root mean square less the rising sessions',
  // annualised in vol points, and has no reading without a session of each kind.
  test("the downside gap reads the two sides' sizes") {
    val r    = Array(-0.02, 0.01, -0.02, 0.01, 0.0, 0.01)
    val want = 100.0 * math.sqrt(252.0) * (0.02 - 0.01)
    val got  = MarketSim.ledgerGapOf(r)
    assert(math.abs(got - want) < 1e-9, s"$got")
    assert(MarketSim.ledgerGapOf(Array(0.01, 0.02)).isNaN)
    assert(MarketSim.ledgerGapOf(Array(-0.01, 0.0)).isNaN)
  }

  // THE STATE PROFILE's reader: 4000 sessions alternating +-1% then +-3% from session 2000, so the
  // trailing sd is a calm or a wild constant (3979 sessions with one, the lowest and highest three
  // tenths 1193 each, calm ones first by session, wild ones last) and |z| stays under 1 but at a
  // spike.  A 10% spike at session 500 is the one 3-sd session in the calm group (ratio
  // (1 + 0.5) / (0 + 0.5) = 3); a 30% spike at 3500 the one in the wild group (1/3 alone, 1 with
  // both); the 21 sessions after a spike carry an inflated sd and fall in neither group.  The 99th
  // percentile by nearest rank is a wild session's sd (the 40th highest, below the 21 inflated by
  // the wild spike), annualised.
  test("the state profile reads spikes by their state") {
    def base(i: Int): Double =
      val a = if i < 2000 then 0.01 else 0.03
      if i % 2 == 0 then a else -a
    val r     = Array.tabulate(4000)(base)
    val calm  = MarketSim.volStateProfileOf(r.updated(500, 0.10))
    val wildR = r.updated(3500, 0.30)
    val wild  = MarketSim.volStateProfileOf(wildR)
    val bothR = wildR.updated(500, 0.10)
    val both  = MarketSim.volStateProfileOf(bothR)
    assertEquals(bits(calm(0)), bits(3.0), s"calm spike ${calm(0)}")
    assertEquals(bits(wild(0)), bits(1.0 / 3.0), s"wild spike ${wild(0)}")
    assertEquals(bits(both(0)), bits(1.0), s"both ${both(0)}")
    // 21 alternating +-a: eleven of one sign and ten of the other
    val a    = 0.03
    val mean = a / 21.0
    val v    = (11.0 * (a - mean) * (a - mean) + 10.0 * (a + mean) * (a + mean)) / 20.0
    val want = math.sqrt(v) * math.sqrt(252.0) * 100.0
    assert(math.abs(both(1) - want) < 1e-9, s"p99 ${both(1)} against $want")
    assert(MarketSim.volStateProfileOf(bothR.take(25)).forall(_.isNaN))
  }

  test("the run-up vol ratio reads the run-up's sessions over the other near-peak ones") {
    // four years rising 0.2 a year at +-1% a day, then four flat years at +-0.5%: the run-up
    // sessions are the first block's after its first year and the quarter after it
    def step(k: Int, drift: Double, size: Double) = drift + (if k % 2 == 0 then size else -size)
    val r = Array.tabulate(1008)(k => step(k, 0.2 / 252.0, 0.01)) ++ Array.tabulate(1008)(k => step(k, 0.0, 0.005))
    val x = MarketSim.runupVolRatioOf(r)
    assert(x > 1.2 && x < 2.0, s"$x")
    // the same volatility in both states reads 1
    val flat = Array.tabulate(1008)(k => step(k, 0.2 / 252.0, 0.005)) ++ Array.tabulate(1008)(k => step(k, 0.0, 0.005))
    assert(math.abs(MarketSim.runupVolRatioOf(flat) - 1.0) < 0.02)
    // a state under a year of sessions is not read
    assert(MarketSim.runupVolRatioOf(r.take(1100)).isNaN)
    assert(MarketSim.runupVolRatioOf(Array.fill(100)(0.0004)).isNaN)
  }

  test("the bear state's up-day share counts the rising sessions of the state") {
    // three years falling 0.12 a year, two up days in every five: after the first year every session
    // opens 10% or more under the peak with a down year behind it
    def fall(k: Int) = if k % 5 < 2 then 0.01 else -0.00746031746031746
    val r = Array.tabulate(756)(fall)
    assert(math.abs(MarketSim.bearUpShareOf(r) - 40.0) < 0.5)
    // a rising path is never in the state, and a state under a year of sessions is not read
    assert(MarketSim.bearUpShareOf(Array.fill(2520)(0.0004)).isNaN)
    assert(MarketSim.bearUpShareOf(r.take(400)).isNaN)
    // a session that does not move is left out of the count
    val still = Array.tabulate(756)(k => if k % 5 == 0 then 0.0 else fall(k))
    assert(math.abs(MarketSim.bearUpShareOf(still) - 25.0) < 0.5)
  }

  test("the volume's detrend is the trailing median's, the session included") {
    // a window of 252 sessions: the first output is the 252nd session less the window's median;
    // after it each session less the median of the 252 ending there, the oldest leaving
    val v   = Array.tabulate(600)(i => math.sin(0.37 * i) + 0.001 * i)
    val got = MarketSim.detrendedLogVolume(v)
    assertEquals(got.length, v.length - 251)
    for t <- 251 until v.length do
      val win = v.slice(t - 251, t + 1).sorted
      val med = 0.5 * (win(125) + win(126))
      assertEquals(bits(got(t - 251)), bits(v(t) - med), s"session $t")
    assert(MarketSim.detrendedLogVolume(v.take(251)).isEmpty)
  }
