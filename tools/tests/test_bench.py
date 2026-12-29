"""Portable offline tests. All capture rows here are *synthetic*, not Minecraft results."""
from io import StringIO
import json
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import unittest
from zipfile import ZipFile

TOOLS=Path(__file__).resolve().parents[1]
sys.path.insert(0,str(TOOLS))
import bench_report as report
import bench_scene as scene
import bench_process as process

def csv(rows): return StringIO(','.join(report.HEADER)+'\n'+'\n'.join(','.join(map(str,row)) for row in rows)+'\n')
def one(tick,ns=10_000_000,offset=None,events=1):
    return [tick,ns,events,100*events,events,200*events,events,50*events,events,50_000_000*(tick-1) if offset is None else offset]

class ReportTests(unittest.TestCase):
    @unittest.skipUnless(shutil.which('java') and shutil.which('javac'), 'a JDK is required for Java recorder contract')
    def test_java_recorder_csv_contract(self):
        source=TOOLS.parent/'src/main/java/com/mentality/tacticalflow/diagnostics/Capture.java'
        with tempfile.TemporaryDirectory() as d:
            fixture=Path(d)/'RecorderFixture.java'
            fixture.write_text('''
import com.mentality.tacticalflow.diagnostics.Capture;
import java.io.OutputStreamWriter;
public class RecorderFixture {
  public static void main(String[] args) throws Exception {
    Capture c = new Capture(20);
    Object mob=new Object();
    for (int i=0;i<20;i++) {
      long t=50_000_000L*i;
      c.beginTick(t); c.goalTick();
      c.beginRequest(Capture.Kind.REPATH,mob,t+5);
      c.beginSearch(mob,t+6); c.finishSearch(mob,t+8);
      c.finishRequest(Capture.Kind.REPATH,mob,t+10);
      c.finishTick(t+1_000_000);
    }
    var out=new OutputStreamWriter(System.out); c.writeCsv(out); out.flush();
  }
}
''')
            subprocess.run(['javac','--release','17','-d',d,str(source),str(fixture)],capture_output=True,check=True)
            out=subprocess.run(['java','-cp',d,'RecorderFixture'],capture_output=True,text=True,check=True)
            r=report.summarize(report.read_rows(StringIO(out.stdout)),0,20,1)
            self.assertEqual((r['tps_interval'],r['tick_work_ms']['p95'],r['totals']['searches'],r['totals']['eligible_goal_ticks']),(20,1,20,20))
    def test_percentiles_from_ticks_not_second_averages(self):
        rows=[one(i,i*1_000_000,100_000_000*(i-1)) for i in range(1,101)]
        r=report.summarize(report.read_rows(csv(rows)),expected_ticks=100,zombies=64)
        self.assertEqual((r['tick_work_ms']['p50'],r['tick_work_ms']['p95'],r['tick_work_ms']['p99']),(50,95,99))
        self.assertEqual((r['ticks_over_50ms'],r['tps_interval']),(50,10))
        self.assertEqual(r['quality_flags'],[]); self.assertIsNone(r['rss_bytes']); self.assertIsNone(r['unique_pursuers'])
    def test_warmup_and_capture_length(self):
        data=report.read_rows(csv([one(i) for i in range(1,11)]))
        r=report.summarize(data,4,10,1)
        self.assertEqual((r['first_tick'],r['last_tick'],r['totals']['start_requests'],r['tps_interval']),(5,10,6,20))
        for warm,count in ((9,10),(-1,10),(0,11)):
            with self.assertRaises(ValueError): report.summarize(data,warm,count,1)
    def test_activity_flags(self):
        zero=report.read_rows(csv([one(1,events=0),one(2,events=0)]))
        self.assertEqual(report.summarize(zero,zombies=0)['quality_flags'],[])
        self.assertTrue(report.summarize(zero,zombies=16)['quality_flags'])
        self.assertTrue(report.summarize(report.read_rows(csv([one(1),one(2)])),zombies=0)['quality_flags'])
    def test_incomplete_or_fabricated_rows(self):
        for rows in ([one(1)],[one(1),one(1)],[one(1),one(3)],[one(1),one(2,offset=1)],[one(1),one(2)[:-1]],
                     [one(1,ns=-1),one(2)],[one(1,ns='NaN'),one(2)],[one(1,offset=1),one(2)]):
            with self.subTest(rows=rows), self.assertRaises(ValueError): report.read_rows(csv(rows))
    def test_rejects_unknown_schema_and_orphan_durations(self):
        with self.assertRaises(ValueError): report.read_rows(StringIO('tick,ms\n1,0\n'))
        r=one(1); r[2]=0
        with self.assertRaises(ValueError): report.read_rows(csv([r,one(2)]))
    def test_real_cli_synthetic_fixture(self):
        with tempfile.TemporaryDirectory() as d:
            p=Path(d)/'synthetic.csv'; p.write_text(csv([one(1,events=0),one(2,events=0)]).getvalue())
            cmd=[sys.executable,str(TOOLS/'bench_report.py'),str(p),'--strict','--zombies','1']
            out=subprocess.run(cmd,capture_output=True,text=True); self.assertEqual(out.returncode,3)
            self.assertFalse(json.loads(out.stdout)['performance_claim'])

def csv2(rows):
    return StringIO(','.join(report.PHASE2_HEADER)+'\n'+'\n'.join(','.join(map(str,row)) for row in rows)+'\n')


def two(tick, *, mode=1, ns=10_000_000, goals=1, hits=None, fallbacks=0, builds_started=0,
        builds_completed=0, build_work=0, build_ns=0, route_ns=0, searches=None):
    if hits is None:
        hits = 1 if mode == 1 else 0
    if searches is None:
        searches = 0 if mode == 1 else 1
    row = one(tick, ns=ns, events=1 if goals else 0)
    row[6:9] = [searches, 50*searches, goals]
    return row + [mode, hits, fallbacks, builds_started, builds_completed, build_work, build_ns, route_ns]


class Phase2ReportTests(unittest.TestCase):
    def pair(self, off=None, perf=None, **kwargs):
        off = off if off is not None else [two(i, mode=0) for i in range(1,21)]
        perf = perf if perf is not None else [two(i, ns=5_000_000) for i in range(1,21)]
        args = dict(expected_ticks=20, zombies=16, warmup=4, operator_verified=True)
        args.update(kwargs)
        return report.compare_pair(report.read_rows(csv2(off)), report.read_rows(csv2(perf)), **args)

    @unittest.skipUnless(shutil.which('java') and shutil.which('javac'), 'a JDK is required for Java recorder contract')
    def test_java_phase2_recorder_csv_contract(self):
        source=TOOLS.parent/'src/main/java/com/mentality/tacticalflow/diagnostics/Capture.java'
        with tempfile.TemporaryDirectory() as d:
            fixture=Path(d)/'RecorderPhase2Fixture.java'
            fixture.write_text('''
import com.mentality.tacticalflow.diagnostics.Capture;
import java.io.OutputStreamWriter;
public class RecorderPhase2Fixture {
  public static void main(String[] args) throws Exception {
    Capture c = new Capture(20,Integer.parseInt(args[0]));
    Object mob=new Object();
    for (int i=0;i<20;i++) {
      long t=50_000_000L*i;
      c.beginTick(t); c.goalTick();
      c.beginRequest(Capture.Kind.REPATH,mob,t+5);
      if (i==1) c.flowBuildStarted();
      if (i==2) c.flowBuildCompleted();
      c.flowBuildWork(5,1000);
      c.flowRoute(i%2==0,7);
      c.beginSearch(mob,t+6); c.finishSearch(mob,t+8);
      c.finishRequest(Capture.Kind.REPATH,mob,t+10);
      c.finishTick(t+1_000_000);
    }
    var out=new OutputStreamWriter(System.out); c.writeCsv(out); out.flush();
  }
}
''')
            subprocess.run(['javac','--release','17','-d',d,str(source),str(fixture)],capture_output=True,check=True)
            for mode,name in ((0,'off'),(1,'performance')):
                out=subprocess.run(['java','-cp',d,'RecorderPhase2Fixture',str(mode)],capture_output=True,text=True,check=True)
                rows=report.read_rows(StringIO(out.stdout))
                summary=report.summarize(rows, expected_ticks=20,zombies=1,expected_mode=name)
                self.assertEqual(summary['schema'],2)
                self.assertEqual(summary['quality_flags'],[])
                self.assertEqual(summary['totals']['flow_build_work'],100*mode)
                self.assertEqual(summary['totals']['flow_builds_started'],mode)
                self.assertEqual(summary['totals']['flow_builds_completed'],mode)
                self.assertEqual(summary['totals']['flow_build_ns'],20_000*mode)
                self.assertEqual(summary['totals']['flow_route_ns'],140*mode)
                self.assertEqual(summary['flow_attempts'],20*mode)
                self.assertEqual(summary['flow_hit_fraction'],.5 if mode else None)

    def test_extended_complete_and_partial_build_work(self):
        # A field may be started in one window and publish in another; sum work
        # and timings without assuming every build succeeds in the same tick.
        rows = [two(1, builds_started=1, build_work=10, build_ns=100),
                two(2, builds_completed=1, build_work=50, build_ns=200, route_ns=70),
                two(3, hits=0, fallbacks=1, searches=1, route_ns=30)]
        parsed = report.read_rows(csv2(rows))
        summary = report.summarize(parsed, expected_ticks=3, zombies=1, expected_mode='performance')
        self.assertEqual(summary['schema'], 2)
        self.assertEqual(summary['mode'], 'performance')
        self.assertEqual(summary['totals']['flow_build_work'], 60)
        self.assertEqual(summary['totals']['flow_build_ns'], 300)
        self.assertEqual(summary['totals']['flow_route_ns'], 100)
        self.assertEqual(summary['totals']['flow_builds_completed'], 1)
        self.assertEqual(summary['flow_attempts'], 3)
        self.assertAlmostEqual(summary['flow_hit_fraction'], 2/3)
        self.assertEqual(summary['quality_flags'], [])
        warm = report.summarize(parsed, warmup=1, zombies=1)
        self.assertEqual(warm['totals']['flow_builds_started'], 0)
        self.assertEqual(warm['totals']['flow_builds_completed'], 1)

    def test_phase2_mode_and_counter_contract(self):
        rows = [two(1,mode=0), two(2,mode=0)]
        result = report.summarize(report.read_rows(csv2(rows)), expected_mode='off', zombies=1)
        self.assertEqual(result['schema'], 2)
        self.assertIsNone(result['flow_hit_fraction'])
        self.assertEqual(result['flow_attempts'], 0)
        with self.assertRaises(ValueError):
            report.summarize(report.read_rows(csv2(rows)), expected_mode='performance')
        invalid = [rows[:1]+[two(2)], [two(1,mode=2),two(2,mode=2)],
                   [two(1,mode=0,hits=1),two(2,mode=0)], [two(1,build_ns=-1),two(2)],
                   [two(1,build_work=2**63),two(2)], [two(1,route_ns=0.1),two(2)],
                   [two(1,hits=0,route_ns=42),two(2)],
                   [two(1)[:-1],two(2)], [two(1)+[42],two(2)]]
        for bad in invalid:
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                report.read_rows(csv2(bad))

    def test_real_flow_hits_do_not_require_vanilla_search(self):
        summary = report.summarize(report.read_rows(csv2([two(1), two(2)])), zombies=16)
        self.assertEqual(summary['totals']['searches'], 0)
        self.assertEqual(summary['quality_flags'], [])
        fallback = [two(i, hits=0, fallbacks=1, searches=1) for i in (1,2)]
        summary = report.summarize(report.read_rows(csv2(fallback)), zombies=16)
        self.assertTrue(any('no shared Path substitutions' in s for s in summary['quality_flags']))
        self.assertEqual(summary['flow_hit_fraction'], 0)
        empty = report.summarize(report.read_rows(csv2([two(i, goals=0, hits=0) for i in (1,2)])), zombies=0)
        self.assertEqual(empty['quality_flags'], [])
        self.assertIsNone(empty['flow_hit_fraction'])
        residual = [two(i, goals=0, hits=0, builds_completed=1) for i in (1,2)]
        self.assertTrue(report.summarize(report.read_rows(csv2(residual)), zombies=0)['quality_flags'])

    def test_matched_pair_summary_keeps_cold_and_warm_separate(self):
        pair = self.pair()
        self.assertEqual(pair['quality_flags'], [])
        self.assertEqual(set(pair['windows']), {'full','warm','cold_start'})
        self.assertEqual(pair['windows']['warm']['off']['first_tick'], 5)
        self.assertEqual(pair['windows']['cold_start']['off']['last_tick'], 4)
        self.assertEqual(pair['windows']['full']['observed_deltas']['tick_work_ms_performance_minus_off']['mean'], -5)
        self.assertFalse(pair['performance_claim'])
        self.assertIsNone(pair['windows']['full']['off']['cpu_percent'])

    def test_activity_guard_only_withholds_materially_lower_window(self):
        perf = [two(i, ns=5_000_000, goals=2 if i<=4 else (0 if i<=6 else 1)) for i in range(1,21)]
        pair = self.pair(perf=perf)
        self.assertFalse(pair['performance_claim'])
        self.assertGreater(pair['windows']['full']['eligible_goal_tick_ratio'],1)
        self.assertLess(pair['windows']['warm']['eligible_goal_tick_ratio'],1)
        self.assertTrue(any('fewer eligible goal ticks' in s for s in pair['cautions']))
        self.assertTrue(any('>5% below OFF' in s for s in pair['quality_flags']))
        self.assertIsNotNone(pair['windows']['full']['observed_deltas'])
        self.assertIsNone(pair['windows']['warm']['observed_deltas'])

    def test_small_activity_difference_is_caution_not_material_gate(self):
        off = [two(i,mode=0,goals=16) for i in range(1,21)]
        perf = [two(i,goals=15 if i==10 else 16) for i in range(1,21)]
        pair = self.pair(off=off,perf=perf)
        self.assertFalse(pair['performance_claim'])
        self.assertEqual(pair['quality_flags'],[])
        self.assertTrue(pair['cautions'])
        self.assertIsNotNone(pair['windows']['warm']['observed_deltas'])

    def test_no_cold_start_hits_does_not_invalidate_warm_comparison(self):
        perf = [two(i,hits=0 if i<=4 else 1,fallbacks=1 if i<=4 else 0) for i in range(1,21)]
        pair = self.pair(perf=perf)
        self.assertEqual(pair['quality_flags'],[])
        self.assertTrue(any('cold start: no shared Path substitutions' in s for s in pair['cautions']))
        self.assertEqual(pair['windows']['cold_start']['performance']['totals']['flow_hits'],0)
        self.assertIsNotNone(pair['windows']['warm']['observed_deltas'])
        self.assertFalse(pair['performance_claim'])

    def test_pair_preserves_and_flags_unmeasured_inter_tick_pause(self):
        off = [two(i,mode=0) for i in range(1,21)]
        for row in off[9:]:
            row[9] += 3_000_000_000
        pair = self.pair(off=off)
        raw = pair['windows']['full']['off']
        self.assertEqual(raw['largest_start_gap_after_tick'],9)
        self.assertAlmostEqual(raw['largest_start_gap_ms'],3050)
        self.assertAlmostEqual(raw['largest_outside_work_gap_ms'],3040)
        self.assertLess(raw['tps_interval'],20)
        self.assertEqual(raw['tick_work_ms']['mean'],10)
        self.assertTrue(any('unmeasured inter-tick interval' in s for s in pair['quality_flags']))
        self.assertIsNone(pair['windows']['full']['observed_deltas'])

    def test_missing_operator_confirmation_does_not_hide_raw_observations(self):
        pair = self.pair(operator_verified=False)
        self.assertTrue(pair['quality_flags'])
        self.assertIsNone(pair['windows']['full']['observed_deltas'])
        self.assertEqual(pair['windows']['full']['performance']['tick_work_ms']['mean'],5)
        self.assertFalse(pair['performance_claim'])

    def test_pair_rejects_mismatched_captures(self):
        for kwargs in (dict(expected_ticks=19),dict(expected_ticks=None),dict(zombies=None),
                       dict(warmup=1),dict(warmup=19),dict(warmup=-1),
                       dict(off=[two(i) for i in range(1,21)]),
                       dict(perf=[two(i,mode=0) for i in range(1,21)]),
                       dict(perf=[two(i) for i in range(1,20)])):
            with self.subTest(kwargs=kwargs), self.assertRaises(ValueError):
                self.pair(**kwargs)
        with self.assertRaises(ValueError):
            report.compare_pair(report.read_rows(csv([one(i) for i in range(1,21)])),
                                report.read_rows(csv2([two(i) for i in range(1,21)])),
                                expected_ticks=20,zombies=16)

    def test_pair_cli_refuses_unverified_comparison(self):
        with tempfile.TemporaryDirectory() as d:
            off=Path(d)/'OFF.csv'; perf=Path(d)/'Performance.csv'
            off.write_text(csv2([two(i,mode=0) for i in range(1,21)]).getvalue())
            perf.write_text(csv2([two(i) for i in range(1,21)]).getvalue())
            cmd=[sys.executable,str(TOOLS/'bench_report.py'),str(perf),'--compare-off',str(off),
                 '--expect-ticks','20','--zombies','16','--warmup','4','--strict']
            result=subprocess.run(cmd,capture_output=True,text=True)
            self.assertEqual(result.returncode,3)
            self.assertTrue(json.loads(result.stdout)['quality_flags'])
            confirmed=subprocess.run(cmd+['--operator-verified'],capture_output=True,text=True)
            self.assertEqual(confirmed.returncode,0)
            self.assertFalse(json.loads(confirmed.stdout)['performance_claim'])
            invalid=subprocess.run(cmd+['--mode','off'],capture_output=True,text=True)
            self.assertEqual(invalid.returncode,2)

def csv21(rows):
    return StringIO(','.join(report.PHASE21_HEADER)+'\n'+'\n'.join(','.join(map(str,row)) for row in rows)+'\n')


def row21(tick, *, geometry_start=0, geometry_complete=0, geometry_reuse=0, goal_obsolete=0,
          reasons=(0,0,0,0,0,0,0), **kwargs):
    return two(tick, **kwargs) + [geometry_start,geometry_complete,geometry_reuse,goal_obsolete,*reasons]


class Phase21ReportTests(unittest.TestCase):
    @unittest.skipUnless(shutil.which('java') and shutil.which('javac'), 'a JDK is required for Java recorder contract')
    def test_java_phase21_recorder_csv_contract(self):
        source=TOOLS.parent/'src/main/java/com/mentality/tacticalflow/diagnostics/Capture.java'
        with tempfile.TemporaryDirectory() as d:
            fixture=Path(d)/'RecorderPhase21Fixture.java'
            fixture.write_text('''
import com.mentality.tacticalflow.diagnostics.Capture;
import java.io.OutputStreamWriter;
public class RecorderPhase21Fixture {
  public static void main(String[] args) throws Exception {
    Capture c = new Capture(20,Integer.parseInt(args[0]),true);
    Object mob=new Object();
    for (int i=0;i<20;i++) {
      long t=50_000_000L*i;
      c.beginTick(t); c.goalTick();
      c.beginRequest(Capture.Kind.REPATH,mob,t+5);
      if (i==1) c.flowGeometryStarted();
      if (i==2) c.flowGeometryCompleted();
      if (i==3) c.flowBuildStarted();
      if (i==4) c.flowGeometryReused();
      if (i==5) c.flowGoalObsolete();
      if (i==15) c.flowBuildCompleted();
      c.flowBuildWork(5,1000);
      if (i<7) c.flowRoute(false,7,Capture.FallbackReason.values()[i]);
      else if (i<14) c.flowRoute(true,13,Capture.FallbackReason.ERROR);
      c.beginSearch(mob,t+6); c.finishSearch(mob,t+8);
      c.finishRequest(Capture.Kind.REPATH,mob,t+10);
      c.finishTick(t+1_000_000);
    }
    var out=new OutputStreamWriter(System.out); c.writeCsv(out); out.flush();
  }
}
''')
            subprocess.run(['javac','--release','17','-d',d,str(source),str(fixture)],capture_output=True,check=True)
            for mode,name in ((0,'off'),(1,'performance')):
                out=subprocess.run(['java','-cp',d,'RecorderPhase21Fixture',str(mode)],capture_output=True,text=True,check=True)
                rows=report.read_rows(StringIO(out.stdout))
                summary=report.summarize(rows, expected_ticks=20,zombies=1,expected_mode=name,expected_schema=3)
                f=summary['flow_diagnostics']
                self.assertEqual(summary['quality_flags'],[])
                self.assertEqual(summary['schema'],3)
                self.assertEqual(summary['totals']['flow_build_work'],100*mode)
                self.assertEqual(summary['totals']['flow_route_ns'],140*mode)
                self.assertEqual(summary['flow_attempts'],14*mode)
                self.assertTrue(all(v==mode for v in f['fallback_reasons']['counts'].values()))
                self.assertEqual(f['geometry']['goal_solves_with_reused_geometry'],mode)
                self.assertEqual(f['geometry']['obsolete_goal_generations_observed'],mode)
                self.assertEqual(f['hit_fraction'],.5 if mode else None)
                if mode:
                    self.assertLess(f['first_hit_tick'],f['first_full_goal_completion_tick'])
                    self.assertNotIn('first_publication_tick',f)
                else:
                    self.assertIsNone(f['first_hit_tick'])

    def test_existing_phase2_budget_measurements_are_descriptive(self):
        rows=[two(1,hits=0,fallbacks=8,searches=8,builds_started=2,build_work=200,build_ns=200000,route_ns=80000),
              two(2,hits=0,fallbacks=4,searches=4,builds_completed=1,build_work=300,build_ns=300000,route_ns=40000)]
        summary=report.summarize(report.read_rows(csv2(rows)), zombies=16)
        f=summary['flow_diagnostics']
        self.assertEqual(f['hit_fraction'],0)
        self.assertEqual(f['fallback_fraction'],1)
        self.assertEqual(f['observed_starts_minus_publications'],1)
        self.assertEqual(f['observed_publications_per_observed_start'],.5)
        self.assertTrue(f['build_activity_without_observed_hits'])
        self.assertEqual(f['observed_build_ns_in_window_without_hits'],500000)
        self.assertEqual(f['observed_build_work_in_window_without_hits'],500)
        self.assertAlmostEqual(f['build_ms_per_tick'],.25)
        self.assertAlmostEqual(f['route_ms_per_attempt'],.01)
        self.assertEqual(f['first_publication_tick'],2)
        self.assertIsNone(f['first_hit_tick'])
        self.assertIsNone(f['canceled_builds'])
        self.assertNotIn('fallback_reasons',f)
        self.assertFalse(summary['performance_claim'])

    def test_geometry_reuse_and_reasons_measured_separately(self):
        rows=[row21(1,hits=0,fallbacks=3,searches=3,reasons=(1,1,1,0,0,0,0),
                    geometry_start=1,build_work=100,build_ns=500000,route_ns=100000),
              row21(2,hits=0,fallbacks=4,searches=4,reasons=(0,0,0,1,1,1,1),
                    geometry_complete=1,builds_started=1,build_work=200,build_ns=600000,route_ns=200000),
              row21(3,hits=2,fallbacks=0,searches=0,geometry_reuse=1,goal_obsolete=1,
                    builds_started=1,builds_completed=1,build_work=300,build_ns=700000,route_ns=300000)]
        result=report.summarize(report.read_rows(csv21(rows)), expected_ticks=3,zombies=16, expected_schema=3)
        f=result['flow_diagnostics']
        self.assertEqual(result['schema'],3)
        self.assertEqual(result['flow_attempts'],9)
        self.assertAlmostEqual(f['hit_fraction'],2/9)
        self.assertAlmostEqual(f['fallback_fraction'],7/9)
        self.assertEqual(sum(f['fallback_reasons']['counts'].values()),7)
        self.assertTrue(all(c==1 for c in f['fallback_reasons']['counts'].values()))
        self.assertTrue(all(c==1/7 for c in f['fallback_reasons']['fractions_of_fallbacks'].values()))
        self.assertEqual(f['geometry']['goal_solves_with_reused_geometry'],1)
        self.assertEqual(f['geometry']['obsolete_goal_generations_observed'],1)
        self.assertEqual(f['geometry']['first_geometry_completion_tick'],2)
        self.assertEqual(f['first_hit_tick'],3)
        self.assertFalse(f['build_activity_without_observed_hits'])
        self.assertIsNone(f['observed_build_ns_in_window_without_hits'])
        self.assertIsNone(f['canceled_builds'])
        self.assertEqual(result['quality_flags'],[])
        warm=report.summarize(report.read_rows(csv21(rows)),warmup=1,zombies=16)
        # Completions without observed starts are normal in a sliced capture.
        self.assertEqual(warm['flow_diagnostics']['geometry']['observed_starts_minus_completions'],-1)
        self.assertIsNone(warm['flow_diagnostics']['geometry']['observed_completions_per_observed_start'])

    def test_empty_and_carry_in_windows_do_not_invent_rates_or_canceled_work(self):
        off=report.summarize(report.read_rows(csv21([row21(i,mode=0,goals=0,searches=0) for i in (1,2)])),zombies=0)
        f=off['flow_diagnostics']
        self.assertIsNone(f['hit_fraction'])
        self.assertIsNone(f['fallback_fraction'])
        self.assertTrue(all(v is None for v in f['fallback_reasons']['fractions_of_fallbacks'].values()))
        self.assertFalse(f['build_activity_without_observed_hits'])
        self.assertEqual(off['quality_flags'],[])
        carried=[row21(1,builds_completed=1,geometry_complete=1,hits=0),row21(2,hits=0)]
        result=report.summarize(report.read_rows(csv21(carried)),zombies=1)
        self.assertEqual(result['flow_diagnostics']['observed_goal_starts_minus_full_completions'],-1)
        self.assertIsNone(result['flow_diagnostics']['canceled_builds'])
        self.assertIsNone(result['flow_diagnostics']['observed_full_goal_completions_per_observed_start'])
        self.assertTrue(result['quality_flags'])

    def test_reason_histogram_requires_exact_per_tick_totals_and_off_quiet(self):
        for row in (row21(1,hits=0,fallbacks=1,reasons=(0,0,0,0,0,0,0)),
                    row21(1,hits=0,fallbacks=1,reasons=(1,1,0,0,0,0,0)),
                    row21(1,mode=0,geometry_start=1), row21(1,mode=0,goal_obsolete=1),
                    row21(1,hits=0,fallbacks=0,reasons=(0,0,0,0,0,0,1)),
                    row21(1,hits=0,fallbacks=1,reasons=(1,0,0,0,0,0,-1)),
                    row21(1)[:-1]):
            with self.subTest(row=row), self.assertRaises(ValueError):
                report.read_rows(csv21([row,row21(2)]))
        # Two incorrect rows whose aggregate totals cancel still must fail.
        bad=[row21(1,hits=0,fallbacks=1),row21(2,hits=0,reasons=(1,0,0,0,0,0,0))]
        with self.assertRaises(ValueError): report.read_rows(csv21(bad))

    def test_pairs_require_same_schema_and_keep_all_no_hit_raw_measurements(self):
        off21=report.read_rows(csv21([row21(i,mode=0,goals=16) for i in range(1,21)]))
        perf21=report.read_rows(csv21([row21(i,hits=0,goals=16,fallbacks=1,searches=1,
                                              reasons=(0,0,1,0,0,0,0),build_work=20,build_ns=100000)
                                        for i in range(1,21)]))
        result=report.compare_pair(off21,perf21,expected_ticks=20,zombies=16,expected_schema=3,operator_verified=True)
        self.assertEqual(result['schema'],3)
        self.assertTrue(result['quality_flags'])
        self.assertIsNone(result['windows']['full']['observed_deltas'])
        self.assertEqual(result['windows']['full']['performance']['flow_diagnostics']['fallback_reasons']['counts']['waiting'],20)
        self.assertFalse(result['performance_claim'])
        off2=report.read_rows(csv2([two(i,mode=0) for i in range(1,21)]))
        with self.assertRaises(ValueError):
            report.compare_pair(off2,perf21,expected_ticks=20,zombies=16,operator_verified=True)
        with self.assertRaises(ValueError):
            report.summarize(off21,expected_schema=2)

    def test_cli_schema_required_can_reject_older_capture(self):
        with tempfile.TemporaryDirectory() as d:
            old=Path(d)/'old.csv'; new=Path(d)/'new.csv'
            old.write_text(csv2([two(i,mode=0) for i in range(1,21)]).getvalue())
            new.write_text(csv21([row21(i,mode=0) for i in range(1,21)]).getvalue())
            cmd=[sys.executable,str(TOOLS/'bench_report.py'),'--expect-schema','3','--mode','off','--expect-ticks','20','--zombies','1','--strict']
            self.assertEqual(subprocess.run(cmd+[str(old)],capture_output=True).returncode,2)
            result=subprocess.run(cmd+[str(new)],capture_output=True,text=True)
            self.assertEqual(result.returncode,0)
            self.assertEqual(json.loads(result.stdout)['schema'],3)


def csv3(rows):
    return StringIO(','.join(report.PHASE3_HEADER)+'\n'+'\n'.join(','.join(map(str,row)) for row in rows)+'\n')


def row3(tick, *, mode=2, goals=1, **columns):
    base=row21(tick=tick,mode=mode,goals=goals,hits=0,searches=1)
    result=dict(zip(report.PHASE21_HEADER,base))
    result.update(dict.fromkeys(report.PHASE3_COUNTERS,0))
    unknown=set(columns)-result.keys()
    if unknown: raise AssertionError(unknown)
    result.update(columns)
    return [result[c] for c in report.PHASE3_HEADER]


class Phase3ReportTests(unittest.TestCase):
    @unittest.skipUnless(shutil.which('java') and shutil.which('javac'), 'a JDK is required for Java recorder contract')
    def test_java_phase3_actual_recorder_all_modes_and_first_attack(self):
        source=TOOLS.parent/'src/main/java/com/mentality/tacticalflow/diagnostics/Capture.java'
        with tempfile.TemporaryDirectory() as d:
            fixture=Path(d)/'RecorderPhase3Fixture.java'
            fixture.write_text('''
import com.mentality.tacticalflow.diagnostics.Capture;
import java.io.OutputStreamWriter;
public class RecorderPhase3Fixture {
  public static void main(String[] args) throws Exception {
    Capture c = new Capture(20,Integer.parseInt(args[0]),4);
    for (int i=0;i<20;i++) {
      long t=50_000_000L*i; c.beginTick(t);
      c.tacticalAccepted(Capture.Sector.REAR,11);
      c.tacticalFallback(Capture.TacticalFallback.NO_ROUTE,13);
      c.flowRoute(false,7,Capture.FallbackReason.WAITING);
      c.flowGeometryCompleted();
      c.goalTick(); c.approachSample(1,7,Capture.Sector.FRONT,true);
      c.goalTick(); c.approachSample(2,7,Capture.Sector.LEFT,false);
      c.goalTick(); c.approachSample(3,8,Capture.Sector.RIGHT,true);
      if (i==0) c.attackResult(1,7,Capture.Sector.FRONT,false);
      if (i==1) c.attackResult(1,7,Capture.Sector.REAR,true);
      if (i==2) c.attackResult(3,8,Capture.Sector.RIGHT,true);
      c.finishTick(t+1_000_000);
    }
    var out=new OutputStreamWriter(System.out); c.writeCsv(out); out.flush();
  }
}
''')
            subprocess.run(['javac','--release','17','-d',d,str(source),str(fixture)],capture_output=True,check=True)
            for mode,name in ((0,'off'),(1,'performance'),(2,'tactical')):
                out=subprocess.run(['java','-cp',d,'RecorderPhase3Fixture',str(mode)],capture_output=True,text=True,check=True)
                rows=report.read_rows(StringIO(out.stdout))
                s=report.summarize(rows,expected_ticks=20,zombies=16,expected_mode=name,expected_schema=4)
                self.assertEqual(len(rows[0]),len(report.PHASE3_HEADER))
                f=s['tactical_diagnostics']
                self.assertEqual(f['attempts'],40 if mode==2 else 0)
                self.assertEqual(f['chosen_waypoint_sectors']['counts']['rear'],20 if mode==2 else 0)
                self.assertEqual(f['fallback_reasons']['counts']['no_route'],20 if mode==2 else 0)
                self.assertEqual(s['totals']['flow_fallback_waiting'],20 if mode==1 else 0)
                self.assertEqual(f['near_position_samples']['total'],60)
                self.assertEqual(f['pre_first_attack_near_position_samples']['counts']['front'],1)
                self.assertEqual(f['pre_first_attack_near_position_samples']['counts']['right'],3)
                self.assertEqual(f['pre_first_attack_near_position_samples']['counts']['left'],20)
                self.assertEqual(f['close_position_samples']['total'],40)
                self.assertEqual(f['occupancy']['target_ticks_with_known_samples'],40)
                self.assertEqual(f['occupancy']['two_plus_sector_target_ticks'],20)
                self.assertEqual(f['occupancy']['all_four_sector_target_ticks'],0)
                self.assertEqual(f['attack_attempts']['total'],3)
                self.assertEqual(f['attack_returned_true']['total'],2)
                self.assertEqual(f['first_observed_attacker_target_pairs']['total'],2)
                self.assertEqual(f['first_observed_attacker_target_pairs']['counts']['rear'],0)
                self.assertEqual(f['first_attack_attempt_tick'],1)
                self.assertEqual(f['first_returned_true_tick'],2)
                self.assertFalse(s['tactical_claim'])

    def test_tactical_partitions_and_behavior_bounds_are_validated(self):
        for row in (row3(1,mode=0,tactical_attempts=1),
                    row3(1,mode=1,tactical_accepted=1),
                    row3(1,mode=2,flow_hits=1),
                    row3(1,tactical_attempts=1),
                    row3(1,tactical_attempts=1,tactical_accepted=1),
                    row3(1,tactical_attempts=1,tactical_fallbacks=1),
                    row3(1,tactical_route_ns=1),
                    row3(1,goals=1,approach_front=2),
                    row3(1,close_right=1),
                    row3(1,approach_front=1,pre_attack_near_left=1),
                    row3(1,approach_front=1,pre_attack_near_front=1,pre_attack_position_dropped_samples=1),
                    row3(1,attack_success_rear=1),
                    row3(1,first_attack_rear=1),
                    row3(1,attack_attempt_front=1,first_attack_front=1,first_attack_dropped_samples=1),
                    row3(1,goals=2,approach_front=2,approach_targets_sampled=1,approach_targets_four=1),
                    row3(1,goals=1,approach_front=1,approach_targets_sampled=1,approach_targets_two_plus=1),
                    row3(1,goals=40,approach_front=40,approach_targets_sampled=33),
                    row3(1,attack_attempt_front=2050,first_attack_front=2050),
                    row3(1)[:-1]):
            with self.subTest(row=row), self.assertRaises(ValueError):
                report.read_rows(csv3([row,row3(2)]))
        with self.assertRaises(ValueError):
            report.read_rows(csv3([row3(1),row3(2,mode=0)]))
        with self.assertRaises(ValueError):
            report.read_rows(csv21([row21(1,mode=2,hits=0),row21(2,mode=2,hits=0)]))

    def test_accepted_rear_path_does_not_invent_rear_attack_or_occupancy(self):
        rows=[row3(i,tactical_attempts=1,tactical_accepted=1,tactical_choice_rear=1,
                   approach_front=1,close_front=1,approach_targets_sampled=1,pre_attack_near_front=1,
                   pre_attack_close_front=1,attack_attempt_front=1,first_attack_front=1) for i in (1,2)]
        result=report.summarize(report.read_rows(csv3(rows)),zombies=16,expected_schema=4)
        f=result['tactical_diagnostics']
        self.assertEqual(f['chosen_waypoint_sectors']['flank_or_rear_fraction'],1)
        self.assertEqual(f['first_observed_attacker_target_pairs']['flank_or_rear_fraction'],0)
        self.assertEqual(f['pre_first_attack_near_position_samples']['flank_or_rear_fraction'],0)
        self.assertEqual(f['occupancy']['all_four_sector_fraction'],0)
        self.assertFalse(result['tactical_claim'])

    def test_tactical_pair_with_fewer_attackers_has_caution_not_success_claim(self):
        off=[row3(i,mode=0,goals=4,approach_front=4,close_front=3,pre_attack_near_front=3,
                 pre_attack_close_front=2,approach_targets_sampled=1,attack_attempt_front=3,
                 first_attack_front=1) for i in range(1,21)]
        tac=[row3(i,mode=2,goals=4,tactical_attempts=1,tactical_accepted=1,tactical_choice_rear=1,
                 approach_rear=4,close_rear=1,pre_attack_near_rear=2,pre_attack_close_rear=1,
                 approach_targets_sampled=1,attack_attempt_rear=1,
                 first_attack_rear=1 if i<=10 else 0) for i in range(1,21)]
        off=report.read_rows(csv3(off)); tac=report.read_rows(csv3(tac))
        pair=report.compare_pair(off,tac,expected_ticks=20,zombies=16,operator_verified=True,expected_schema=4,expected_variant='tactical')
        self.assertEqual(pair['comparison_mode'],'tactical')
        self.assertEqual(pair['quality_flags'],[])
        self.assertTrue(any('fewer actual attack attempts' in w for w in pair['cautions']))
        delta=pair['windows']['full']['observed_behavior_deltas']
        self.assertEqual(delta['pre_first_attack_near_flank_or_rear_fraction_tactical_minus_off'],1)
        self.assertEqual(delta['first_attack_flank_or_rear_fraction_tactical_minus_off'],1)
        self.assertEqual(delta['attack_attempts_tactical_minus_off'],-40)
        self.assertEqual(delta['first_attack_pairs_tactical_minus_off'],-10)
        self.assertFalse(pair['tactical_claim'])
        unknown=report.compare_pair(off,tac,expected_ticks=20,zombies=16,operator_verified=False)
        self.assertIsNone(unknown['windows']['full']['observed_behavior_deltas'])
        with self.assertRaises(ValueError):
            report.compare_pair(off,tac,expected_ticks=20,zombies=16,operator_verified=True,expected_variant='performance')

    def test_no_contact_or_accepted_route_withholds_tactical_attribution(self):
        off=[row3(i,mode=0,goals=2,approach_front=2,approach_targets_sampled=1,attack_attempt_front=1,
                 first_attack_front=1) for i in range(1,21)]
        tac=[row3(i,goals=2,tactical_attempts=1,tactical_fallbacks=1,tactical_fallback_no_route=1,
                 approach_rear=2,approach_targets_sampled=1) for i in range(1,21)]
        pair=report.compare_pair(report.read_rows(csv3(off)),report.read_rows(csv3(tac)),
                                 expected_ticks=20,zombies=16,operator_verified=True)
        self.assertTrue(pair['quality_flags'])
        self.assertIsNone(pair['windows']['full']['observed_behavior_deltas'])
        self.assertEqual(pair['windows']['full']['tactical']['tactical_diagnostics']['near_position_samples']['total'],40)
        self.assertFalse(pair['tactical_claim'])

    def test_first_attack_and_occupancy_overflow_are_reported(self):
        row=row3(1,goals=40,approach_front=40,approach_targets_sampled=32,approach_occupancy_dropped_samples=8,
                 attack_attempt_front=4,first_attack_front=2,first_attack_dropped_samples=2,
                 pre_attack_position_dropped_samples=1,pre_attack_near_front=30)
        r=report.summarize(report.read_rows(csv3([row,row3(2)])),zombies=16)
        f=r['tactical_diagnostics']
        self.assertEqual(f['first_attack_pair_dropped_events'],2)
        self.assertEqual(f['pre_attack_position_dropped_events'],1)
        self.assertEqual(f['occupancy']['dropped_samples'],8)
        self.assertTrue(any('capacity' in s for s in f['behavior_flags']))
        self.assertTrue(any('deduplication' in s for s in f['behavior_flags']))


def csv31(rows):
    return StringIO(','.join(report.PHASE31_HEADER)+'\n'+'\n'.join(','.join(map(str,row)) for row in rows)+'\n')


def row31(tick, *, mode=2, goals=1, **columns):
    earlier={k:v for k,v in columns.items() if k not in report.PHASE31_COUNTERS}
    base=row3(tick,mode=mode,goals=goals,**earlier)
    result=dict(zip(report.PHASE3_HEADER,base))
    result.update(dict.fromkeys(report.PHASE31_COUNTERS,0))
    unknown=set(columns)-result.keys()
    if unknown: raise AssertionError(unknown)
    result.update(columns)
    return [result[c] for c in report.PHASE31_HEADER]


class Phase31ReportTests(unittest.TestCase):
    @unittest.skipUnless(shutil.which('java') and shutil.which('javac'), 'a JDK is required for Java recorder contract')
    def test_java_phase31_recorder_lifecycle_modes_and_stage_partition(self):
        source=TOOLS.parent/'src/main/java/com/mentality/tacticalflow/diagnostics/Capture.java'
        with tempfile.TemporaryDirectory() as d:
            fixture=Path(d)/'RecorderPhase31Fixture.java'
            fixture.write_text('''
import com.mentality.tacticalflow.diagnostics.Capture;
import java.io.OutputStreamWriter;
public class RecorderPhase31Fixture {
  public static void main(String[] args) throws Exception {
    Capture c = new Capture(20,Integer.parseInt(args[0]),5);
    for (int i=0;i<20;i++) {
      long t=50_000_000L*i; c.beginTick(t);
      c.goalTick(); c.approachSample(1,7,Capture.Sector.FRONT,true);
      if (i==0) {
        c.tacticalAccepted(Capture.Kind.START,Capture.Sector.REAR,11);
        c.tacticalSpliceReturned();
        c.tacticalFallback(Capture.Kind.START,Capture.TacticalFallback.BUDGET,null,13);
      }
      if (i==1) {
        c.tacticalAccepted(Capture.Kind.REPATH,Capture.Sector.LEFT,15);
        c.tacticalSpeculativeReturned();
        c.tacticalFallback(Capture.Kind.REPATH,Capture.TacticalFallback.UNSUPPORTED,Capture.TacticalUnsupported.VISIBILITY_UNKNOWN,17);
        c.tacticalCachedRequest(Capture.Kind.REPATH);
        c.tacticalFallback(Capture.Kind.REPATH,Capture.TacticalFallback.NO_ROUTE,Capture.TacticalUnsupported.ORIGINAL_PATH,21);
        c.tacticalFallback(Capture.Kind.REPATH,Capture.TacticalFallback.CLOSE_OR_DIRECT,null,1);
        c.tacticalPressureDirect();
      }
      if (i==2) c.tacticalInstalled(Capture.Kind.START,Capture.Sector.REAR);
      if (i==3) c.tacticalHeld(Capture.Sector.REAR,true);
      if (i==4) {
        c.tacticalHeld(Capture.Sector.REAR,false);
        c.tacticalWaypointPassed(Capture.Sector.REAR);
      }
      if (i==5) {
        c.tacticalInstalled(Capture.Kind.REPATH,Capture.Sector.LEFT);
        c.tacticalHeld(Capture.Sector.LEFT,true);
      }
      if (i==6) c.attackResult(1,7,Capture.Sector.FRONT,true);
      c.finishTick(t+1_000_000);
    }
    var out=new OutputStreamWriter(System.out); c.writeCsv(out); out.flush();
  }
}
''')
            subprocess.run(['javac','--release','17','-d',d,str(source),str(fixture)],capture_output=True,check=True)
            for mode,name in ((0,'off'),(1,'performance'),(2,'tactical')):
                out=subprocess.run(['java','-cp',d,'RecorderPhase31Fixture',str(mode)],capture_output=True,text=True,check=True)
                rows=report.read_rows(StringIO(out.stdout))
                s=report.summarize(rows,expected_ticks=20,zombies=16,expected_mode=name,expected_schema=5)
                f=s['tactical_lifecycle']
                expected=int(mode==2)
                self.assertEqual(f['request_stages']['start']['attempts'],2*expected)
                self.assertEqual(f['request_stages']['start']['budget'],expected)
                self.assertEqual(f['request_stages']['repath']['attempts'],4*expected)
                self.assertEqual(f['request_stages']['repath']['cached_path_opportunities'],expected)
                self.assertEqual(f['unsupported_detail']['counts']['visibility_unknown'],expected)
                self.assertEqual(f['original_direct_path_no_route_events'],expected)
                self.assertEqual(f['pressure_cohort_direct_events'],expected)
                self.assertEqual(f['returned_by_mechanism'],{'local_splice':expected,'native_speculative':expected})
                self.assertEqual(f['low_level_returned'],2*expected)
                self.assertEqual(f['confirmed_installations']['total'],2*expected)
                self.assertEqual(f['held_path_goal_tick_samples']['total'],3*expected)
                self.assertEqual(f['node_index_progress_samples']['total'],2*expected)
                self.assertEqual(f['waypoint_index_pass_events']['total'],expected)
                self.assertEqual(f['first_installed_tick'],3 if expected else None)
                self.assertIsNone(f['actual_physical_waypoint_arrivals'])
                self.assertFalse(s['tactical_claim'])
                self.assertEqual(s['tactical_diagnostics']['attack_attempts']['total'],1)
                if expected:
                    warm=report.summarize(rows,warmup=2,zombies=16,expected_schema=5)
                    life=warm['tactical_lifecycle']
                    self.assertEqual(life['low_level_returned'],0)
                    self.assertEqual(life['confirmed_installations']['total'],2)
                    self.assertEqual(life['observed_returned_minus_installed'],-2)
                    self.assertIsNone(life['confirmed_installations_per_observed_return'])
                    self.assertFalse(any('no accepted tactical' in flag for flag in warm['quality_flags']))

    def test_phase31_invalid_partitions_and_bounds(self):
        good_return=dict(tactical_attempts=1,tactical_accepted=1,tactical_choice_rear=1,
                         tactical_start_attempts=1,tactical_start_returned=1,tactical_splice_returned=1)
        good_unsupported=dict(tactical_attempts=1,tactical_fallbacks=1,tactical_fallback_unsupported=1,
                              tactical_repath_attempts=1,tactical_repath_fallbacks=1,tactical_repath_unsupported=1,
                              tactical_unsupported_visibility_unknown=1)
        cases=[
            row31(1,mode=0,tactical_held_front=1),
            row31(1,mode=1,tactical_installed_start=1,tactical_installed_front=1),
            row31(1,**dict(good_return,tactical_start_returned=0)),
            row31(1,**dict(good_return,tactical_splice_returned=0)),
            row31(1,**dict(good_return,tactical_speculative_returned=1)),
            row31(1,**dict(good_unsupported,tactical_unsupported_visibility_unknown=0)),
            row31(1,**dict(good_unsupported,tactical_repath_unsupported=0)),
            row31(1,**dict(good_unsupported,tactical_repath_budget=1)),
            row31(1,tactical_progress_rear=1),
            row31(1,tactical_installed_start=1),
            row31(1,tactical_no_route_original=1),
            row31(1,tactical_pressure_direct=1),
            row31(1,tactical_cached_repath_requests=1),
        ]
        for row in cases:
            with self.subTest(row=row), self.assertRaises(ValueError):
                report.read_rows(csv31([row,row31(2)]))
        with self.assertRaises(ValueError):
            report.read_rows(csv31([row31(1),row31(2,mode=0)]))

    def test_observed_install_and_hold_not_inferred_from_low_level_returns(self):
        extra=dict(tactical_attempts=1,tactical_accepted=1,tactical_choice_rear=1,
                   tactical_start_attempts=1,tactical_start_returned=1,tactical_splice_returned=1,
                   approach_front=1,approach_targets_sampled=1,attack_attempt_front=1)
        rows=report.read_rows(csv31([row31(i,**extra) for i in (1,2)]))
        s=report.summarize(rows,zombies=16)
        f=s['tactical_lifecycle']
        self.assertEqual(f['low_level_returned'],2)
        self.assertEqual(f['confirmed_installations']['total'],0)
        self.assertEqual(f['held_path_goal_tick_samples']['total'],0)
        self.assertTrue(any('no confirmed installation' in flag for flag in s['quality_flags']))
        self.assertIsNone(f['first_installed_tick'])
        self.assertIsNone(f['actual_unique_completed_tactical_paths'])
        self.assertFalse(s['tactical_claim'])

    def test_natural_cached_opportunities_do_not_imply_more_native_searches(self):
        row=row31(1,searches=0,search_ns=0,tactical_attempts=1,tactical_accepted=1,
                  tactical_choice_rear=1,tactical_repath_attempts=1,tactical_repath_returned=1,
                  tactical_splice_returned=1,tactical_cached_repath_requests=1)
        s=report.summarize(report.read_rows(csv31([row,row31(2)])),expected_schema=5)
        self.assertEqual(s['tactical_lifecycle']['request_stages']['repath']['cached_path_opportunities'],1)
        self.assertEqual(s['tactical_lifecycle']['returned_by_mechanism']['local_splice'],1)
        self.assertEqual(s['totals']['searches'],1) # only second row's existing native search

    def test_old_schema4_is_not_relabeled_as_lifecycle_evidence(self):
        old=report.read_rows(csv3([row3(1),row3(2)]))
        summary=report.summarize(old,expected_schema=4)
        self.assertNotIn('tactical_lifecycle',summary)
        new=report.read_rows(csv31([row31(1,mode=0),row31(2,mode=0)]))
        with self.assertRaises(ValueError):
            report.compare_pair(new,old,expected_ticks=2,zombies=16,operator_verified=True)
        with self.assertRaises(ValueError): report.summarize(old,expected_schema=5)


def csv32(rows):
    return StringIO(','.join(report.PHASE32_HEADER)+'\n'+'\n'.join(','.join(map(str,row)) for row in rows)+'\n')


def row32(tick, *, mode=2, goals=1, **columns):
    earlier={k:v for k,v in columns.items() if k not in report.PHASE32_COUNTERS}
    base=row31(tick,mode=mode,goals=goals,**earlier)
    result=dict(zip(report.PHASE31_HEADER,base))
    result.update(dict.fromkeys(report.PHASE32_COUNTERS,0))
    unknown=set(columns)-result.keys()
    if unknown: raise AssertionError(unknown)
    result.update(columns)
    return [result[c] for c in report.PHASE32_HEADER]


class Phase32ReportTests(unittest.TestCase):
    @unittest.skipUnless(shutil.which('java') and shutil.which('javac'), 'a JDK is required for Java recorder contract')
    def test_java_phase32_recorder_crowd_close_retention_and_retirement(self):
        source=TOOLS.parent/'src/main/java/com/mentality/tacticalflow/diagnostics/Capture.java'
        with tempfile.TemporaryDirectory() as d:
            fixture=Path(d)/'RecorderPhase32Fixture.java'
            fixture.write_text('''
import com.mentality.tacticalflow.diagnostics.Capture;
import java.io.OutputStreamWriter;
public class RecorderPhase32Fixture {
  public static void main(String[] args) throws Exception {
    Capture c = new Capture(20,Integer.parseInt(args[0]),6);
    for(int i=0;i<20;i++) {
      long t=50_000_000L*i; c.beginTick(t);
      c.goalTick(); c.approachSample(1,7,Capture.Sector.FRONT,true);
      c.tacticalCrowdObserved(Capture.CrowdSource.GOAL_TICK,1,1,false,i==4,10);
      if (i==0) {
        c.tacticalCrowdObserved(Capture.CrowdSource.NATURAL_REQUEST,5,3,true,false,120);
        c.tacticalCloseRerouteRequired(Capture.Kind.REPATH);
        c.tacticalCloseRerouteCost(Capture.Kind.REPATH,5000);
        c.tacticalPressureOverride(Capture.Kind.REPATH);
        c.tacticalAccepted(Capture.Kind.REPATH,Capture.Sector.LEFT,5500);
        c.tacticalSpliceReturned();
        c.tacticalCloseBypassReturned(Capture.Kind.REPATH);
      }
      if (i==1) {
        c.tacticalInstalled(Capture.Kind.REPATH,Capture.Sector.LEFT);
        c.tacticalCloseBypassInstalled();
        c.tacticalHeld(Capture.Sector.LEFT,true);
        c.tacticalCloseBypassHeld(true);
      }
      if (i==2) {
        c.tacticalRouteKept(Capture.Kind.REPATH,true);
        c.tacticalHeld(Capture.Sector.LEFT,false);
        c.tacticalCloseBypassHeld(false);
      }
      if (i==3) {
        c.tacticalRouteRetired(Capture.RouteRetireReason.TARGET_CHANGED,true);
        c.tacticalAccepted(Capture.Kind.REPATH,Capture.Sector.RIGHT,23);
        c.tacticalSpliceReturned();
        c.tacticalRouteRetargeted(Capture.Kind.REPATH);
        c.tacticalCloseBypassReturned(Capture.Kind.REPATH); // carry-in close origin; no fresh required event
      }
      if (i==4) {
        c.tacticalInstalled(Capture.Kind.REPATH,Capture.Sector.RIGHT);
        c.tacticalCloseBypassInstalled();
      }
      if (i==5) {
        c.tacticalCrowdObserved(Capture.CrowdSource.NATURAL_REQUEST,2,1,false,true,130);
        c.tacticalFallback(Capture.Kind.START,Capture.TacticalFallback.CLOSE_OR_DIRECT,null,7);
        c.tacticalCloseSkip(Capture.Kind.START,Capture.CloseSkip.MOTION_UNPROVEN);
      }
      if (i==6) {
        c.tacticalRouteRetired(Capture.RouteRetireReason.PATH_FINISHED,true);
        c.attackResult(1,7,Capture.Sector.FRONT,true);
      }
      c.finishTick(t+1_000_000);
    }
    var out=new OutputStreamWriter(System.out); c.writeCsv(out); out.flush();
  }
}
''')
            subprocess.run(['javac','--release','17','-d',d,str(source),str(fixture)],capture_output=True,check=True)
            for mode,name in ((0,'off'),(1,'performance'),(2,'tactical')):
                out=subprocess.run(['java','-cp',d,'RecorderPhase32Fixture',str(mode)],capture_output=True,text=True,check=True)
                rows=report.read_rows(StringIO(out.stdout))
                s=report.summarize(rows,expected_ticks=20,zombies=16,expected_mode=name,expected_schema=6)
                f=s['crowd_diagnostics']; expected=int(mode==2)
                self.assertEqual(len(rows[0]),len(report.PHASE32_HEADER))
                self.assertEqual(f['measured_crowd_sources']['goal']['observations'],20*expected)
                self.assertIsNone(f['measured_crowd_sources']['goal']['blocked_classifications'])
                request=f['measured_crowd_sources']['request']
                self.assertEqual(request['observations'],2*expected)
                self.assertEqual(request['inspected_candidates'],7*expected)
                self.assertEqual(request['nearby_relevant_samples'],4*expected)
                self.assertEqual(request['blocked_classifications'],expected)
                self.assertEqual(request['truncated_observations'],expected)
                self.assertAlmostEqual(request['observed_ms'],250*expected/1e6)
                self.assertEqual(f['close_decisions_by_stage']['repath']['close_reroute_required'],expected)
                self.assertEqual(f['close_decisions_by_stage']['repath']['pressure_cohort_overrides'],expected)
                self.assertEqual(f['close_decisions_by_stage']['repath']['existing_close_path_kept'],expected)
                self.assertEqual(f['close_decisions_by_stage']['repath']['rebuilt_path_retargeted'],expected)
                self.assertEqual(f['returned_close_bypass'],2*expected)
                self.assertEqual(f['confirmed_close_installations'],2*expected)
                self.assertEqual(f['close_held_goal_tick_samples'],2*expected)
                self.assertEqual(f['close_node_progress_samples'],expected)
                self.assertEqual(f['observed_close_retirements_by_reason']['target_changed'],expected)
                self.assertEqual(f['observed_retirements_by_reason']['path_finished'],expected)
                self.assertEqual(f['close_decisions_by_stage']['start']['close_gate_skip_reasons']['motion_unproven'],expected)
                self.assertEqual(s['totals']['tactical_attempts'],3*expected) # kept never adds an attempt
                self.assertEqual(s['tactical_diagnostics']['attack_attempts']['total'],1)
                self.assertIsNone(f['unique_blocked_followers'])
                self.assertIsNone(f['actual_physical_bypass_arrivals'])
                self.assertFalse(s['tactical_claim'])
                if mode==2: self.assertEqual(s['quality_flags'],[])
                elif mode==0: self.assertTrue(any('no measured vanilla searches' in x for x in s['quality_flags']))
                else: self.assertTrue(any('no shared Path substitutions' in x for x in s['quality_flags']))

    def test_schema6_subset_validation(self):
        for row in (row32(1,mode=0,crowd_goal_observations=1),
                    row32(1,mode=1,tactical_kept_repath=1),
                    row32(1,crowd_goal_observations=1,crowd_goal_blocked=1),
                    row32(1,crowd_request_observations=1,crowd_request_inspected=1,crowd_request_nearby=2),
                    row32(1,crowd_request_observations=1,crowd_request_blocked=2),
                    row32(1,crowd_request_observations=1,crowd_request_truncated=2),
                    row32(1,crowd_request_observe_ns=1),
                    row32(1,tactical_close_start_required=1),
                    row32(1,tactical_close_start_ns=1),
                    row32(1,tactical_pressure_override_repath=1),
                    row32(1,tactical_close_bypass_returned_repath=1),
                    row32(1,tactical_close_bypass_installed=1),
                    row32(1,tactical_close_bypass_held=1),
                    row32(1,tactical_close_bypass_progress=1),
                    row32(1,tactical_kept_close_repath=1),
                    row32(1,tactical_retargeted_repath=1),
                    row32(1,tactical_retired_close_path_finished=1),
                    row32(1,tactical_close_skip_start_no_snapshot=1),
                    row32(1)[:-1]):
            with self.subTest(row=row), self.assertRaises(ValueError):
                report.read_rows(csv32([row,row32(2)]))
        with self.assertRaises(ValueError):
            report.read_rows(csv32([row32(1),row32(2,mode=0)]))

    def test_kept_existing_close_route_outside_attempts_and_prior_capture_retirement(self):
        rows=[row32(1,tactical_kept_repath=1,tactical_kept_close_repath=1,
                    tactical_retired_target_changed=1,tactical_retired_close_target_changed=1),
              row32(2,tactical_held_left=1,tactical_progress_left=1,tactical_close_bypass_held=1,tactical_close_bypass_progress=1)]
        summary=report.summarize(report.read_rows(csv32(rows)),zombies=16,expected_schema=6)
        f=summary['crowd_diagnostics']
        self.assertEqual(summary['totals']['tactical_attempts'],0)
        self.assertEqual(f['close_decisions_by_stage']['repath']['existing_close_path_kept'],1)
        self.assertEqual(f['observed_close_retirements_by_reason']['target_changed'],1)
        self.assertEqual(f['close_held_goal_tick_samples'],1)
        self.assertFalse(any('no accepted tactical' in flag for flag in summary['quality_flags']))
        self.assertIsNone(f['actual_physical_bypass_arrivals'])
        self.assertFalse(summary['tactical_claim'])

    def test_invalid_crowd_instrumentation_report_and_no_false_success(self):
        summary=report.summarize(report.read_rows(csv32([row32(1,crowd_request_invalid=1),row32(2)])),zombies=16)
        f=summary['crowd_diagnostics']
        self.assertEqual(f['measured_crowd_sources']['request']['invalid_instrumentation_events'],1)
        self.assertEqual(f['measured_crowd_sources']['request']['observations'],0)
        self.assertIsNone(f['measured_crowd_sources']['request']['blocked_fraction'])
        self.assertTrue(any('invalid crowd instrumentation' in flag for flag in summary['quality_flags']))
        self.assertFalse(summary['tactical_claim'])

    def test_schema5_has_no_reconstructed_crowd_metrics(self):
        old=report.read_rows(csv31([row31(1),row31(2)]))
        result=report.summarize(old,expected_schema=5)
        self.assertNotIn('crowd_diagnostics',result)
        new=report.read_rows(csv32([row32(1,mode=0),row32(2,mode=0)]))
        with self.assertRaises(ValueError):
            report.compare_pair(new,old,expected_ticks=2,zombies=16,operator_verified=True)
        with self.assertRaises(ValueError): report.summarize(old,expected_schema=6)


class SceneTests(unittest.TestCase):
    def test_entire_matrix(self):
        # Check count, unique starts, limits, and function references in every matrix cell.
        for terrain in scene.TERRAINS:
            for n in scene.POPULATIONS:
                for players in (1,2):
                    for motion in ('still','steps'):
                        f=scene.scene(terrain,n,players,99,motion)
                        lines='\n'.join(v for k,v in f.items() if k.endswith('.mcfunction')).splitlines()
                        positions=[tuple(l.split()[2:5]) for l in lines if l.startswith('summon minecraft:zombie ')]
                        self.assertEqual(len(set(positions)),n); self.assertEqual(len(positions),n)
                        self.assertTrue(all('IsBaby:0b' in l and 'NoAI:1b' in l and 'PersistenceRequired:1b' in l for l in lines if l.startswith('summon ')))
                        for l in lines:
                            for path in re.findall(r'\b(?:function|clear) tfbench:([\w/]+)',l):
                                self.assertIn(f'data/tfbench/functions/{path}.mcfunction',f)
                            if l.startswith('fill '):
                                x,y,z,x2,y2,z2=map(int,l.split()[1:7]); self.assertLessEqual((abs(x2-x)+1)*(abs(y2-y)+1)*(abs(z2-z)+1),32768)
                        self.assertFalse(any('forceload' in l for l in lines))
                        self.assertFalse(any('/tags/functions/' in k for k in f))
    def test_same_seed_and_no_file_overwrite(self):
        with tempfile.TemporaryDirectory() as d:
            def cli(name):
                return subprocess.run([sys.executable,str(TOOLS/'bench_scene.py'),'--terrain','chicane','--out',str(Path(d)/name)],capture_output=True)
            self.assertEqual(cli('a.zip').returncode,0); before=(Path(d)/'a.zip').read_bytes()
            self.assertNotEqual(cli('a.zip').returncode,0); self.assertEqual(cli('b.zip').returncode,0)
            self.assertEqual(before,(Path(d)/'b.zip').read_bytes()); self.assertEqual(before,(Path(d)/'a.zip').read_bytes())
            with ZipFile(Path(d)/'a.zip') as z: self.assertEqual(json.loads(z.read('pack.mcmeta'))['pack']['pack_format'],15)
    def test_optional_warm_probe_stages_fresh_seekers_without_changing_population(self):
        pack=scene.scene('flat',16,1,2312,'still',200,True,45)
        fs='data/tfbench/functions/'
        summon=[line for line in pack[fs+'internal/spawn.mcfunction'].splitlines() if line.startswith('summon ')]
        self.assertEqual(len(summon),16)
        self.assertEqual(sum('tfbench_warm' in line for line in summon),2)
        self.assertEqual(sum('tfbench_fresh' in line for line in summon),14)
        self.assertTrue(all('NoAI:1b' in line and 'tfbench_z' in line for line in summon))
        warm=[line for line in summon if 'tfbench_warm' in line]
        fresh=[line for line in summon if 'tfbench_fresh' in line]
        def dist(line):
            x,_,z=map(float,line.split()[2:5])
            return (x-.5)**2+(z-7.5)**2
        self.assertGreaterEqual(min(map(dist,warm)),max(map(dist,fresh)))
        self.assertIn('tag=tfbench_z,tag=tfbench_warm',pack[fs+'internal/release.mcfunction'])
        self.assertIn('schedule function tfbench:internal/release_fresh 45t replace',pack[fs+'internal/release.mcfunction'])
        self.assertNotIn('tag=tfbench_fresh',pack[fs+'internal/release.mcfunction'])
        self.assertIn('gamemode=survival,distance=..0.49',pack[fs+'internal/release_fresh.mcfunction'])
        self.assertIn('PROBE INVALID',pack[fs+'internal/release_fresh.mcfunction'])
        self.assertIn('tag=tfbench_z,tag=tfbench_fresh',pack[fs+'internal/fresh.mcfunction'])
        self.assertIn('schedule clear tfbench:internal/release_fresh',pack[fs+'clear.mcfunction'])
        metadata=json.loads(pack['tfbench-scenario.json'])
        self.assertEqual((metadata['warm_probe_delay'], metadata['warm_probe_initial'],metadata['zombies']),(45,2,16))
        self.assertFalse(any('forceload' in line or 'attribute ' in line for v in pack.values() for line in v.splitlines()))
        self.assertNotIn(fs+'internal/release_fresh.mcfunction',scene.scene('flat',16,1,2312,'still',200,True))
        self.assertEqual(pack,scene.scene('flat',16,1,2312,'still',200,True,45))

    def test_warm_probe_rejects_unsuitable_modes(self):
        valid=('flat',16,1,2312,'still',200,True,45)
        for i,v in ((0,'chicane'),(1,1),(2,2),(4,'steps'),(5,60),(6,False),(7,-1),(7,61),(7,19)):
            args=list(valid);args[i]=v
            with self.subTest(args=args), self.assertRaises(ValueError):
                scene.scene(*args)

    def test_block_maze_has_full_cube_barriers_and_reachable_stances(self):
        pack=scene.scene('block-maze',256,1,2312,'steps',600,True)
        fs='data/tfbench/functions/'
        barriers=set()
        for line in pack[fs+'internal/setup.mcfunction'].splitlines():
            if line.endswith(' minecraft:smooth_stone') and line.startswith('fill '):
                x,y,z,x2,y2,z2=map(int,line.split()[1:7])
                if y==scene.Y+1:
                    self.assertEqual(y2,scene.Y+3)
                    barriers.update((a,b) for a in range(x,x2+1) for b in range(z,z2+1))
        self.assertEqual(barriers,{(x,-5) for x in range(-11,-2)}|{(x,0) for x in range(2,12)})
        # Pure geometry connectivity at the test Y layer; NOT proof of
        # Vanilla acquisition/LOS, path limits, field hits or collisions.
        free={(x,z) for x in range(-22,23) for z in range(-22,23)}-barriers
        walk={(0,7)}; pending=[(0,7)]
        while pending:
            x,z=pending.pop()
            for n in ((x+1,z),(x-1,z),(x,z+1),(x,z-1)):
                if n in free and n not in walk:
                    walk.add(n);pending.append(n)
        self.assertIn((0,7),free)
        for line in pack[fs+'internal/spawn.mcfunction'].splitlines():
            if line.startswith('summon '):
                x,y,z=map(float,line.split()[2:5])
                self.assertEqual(y,scene.Y+1)
                self.assertIn((int(x-.5),int(z-.5)),walk)
        for goal in ((5,7),(5,12),(-5,12),(-5,7)):
            self.assertIn(goal,walk)

    def test_control_pack_independent_of_mod(self):
        for cap in (True,False):
            f=scene.scene(capture=cap)
            refs=[v for k,v in f.items() if k.endswith('.mcfunction') and 'run tacticalflow capture' in v]
            self.assertEqual(len(refs),int(cap))
    def test_bad_args(self):
        for args in (('forest',16),('flat',17),('flat',0,3),('flat',16,1,1,'bad'),('flat',16,1,1,'still',5)):
            with self.assertRaises(ValueError): scene.scene(*args)

class ProcessTests(unittest.TestCase):
    def test_stat_comm_parentheses(self):
        f=['S']+['0']*21
        for index,value in [(11,90),(12,10),(19,123),(21,42)]: f[index]=str(value)
        self.assertEqual(process.parse_stat('987 (java (17) test) '+' '.join(f)),(123,100,42))


def csv33(rows):
    return StringIO(','.join(report.PHASE33_HEADER)+'\n'+'\n'.join(','.join(map(str,row)) for row in rows)+'\n')


def row33(tick, *, mode=2, **columns):
    earlier={k:v for k,v in columns.items() if k not in report.PHASE33_COUNTERS}
    data=dict(zip(report.PHASE32_HEADER,row32(tick,mode=mode,**earlier)))
    data.update(dict.fromkeys(report.PHASE33_COUNTERS,0))
    data.update(columns)
    return [data[c] for c in report.PHASE33_HEADER]


class Phase33ReportTests(unittest.TestCase):
    def test_partition_compatible_modes_and_assessments(self):
        for mode in (0,1,2):
            assessments={'tactical_target_grounded':1,'tactical_target_reject_partial_y':2} if mode==2 else {}
            rows=report.read_rows(csv33([
                row33(1,mode=mode,approach_front=1,approach_target_airborne=1,**assessments),
                row33(2,mode=mode,approach_left=1,approach_target_grounded=1)]))
            s=report.summarize(rows,expected_schema=7)
            g=s['target_ground_diagnostics']
            self.assertEqual(g['assessment_events'],3 if mode==2 else 0)
            self.assertEqual(g['actual_near_position_samples_by_target_ground_state'],{'airborne':1,'grounded':1})
            self.assertEqual(g['airborne_near_sample_fraction'],.5)
            self.assertIn('crowd_diagnostics',s)
            self.assertFalse(s['tactical_claim'])
        for bad in (row33(1,mode=0,tactical_target_grounded=1),
                    row33(1,mode=2,approach_front=1),
                    row33(1,mode=2,approach_target_grounded=1)):
            with self.assertRaises(ValueError):
                report.read_rows(csv33([bad,row33(2,mode=bad[10])]))

    def test_schema7_tactical_occupancy_and_airborne_return_subsets(self):
        for bad in (row33(1,mode=0,tactical_measured_occupancy_used=1),
                    row33(1,mode=1,tactical_low_airborne_returned=1),
                    row33(1,tactical_low_airborne_returned=1,tactical_target_low_airborne=1)):
            with self.assertRaises(ValueError):
                report.read_rows(csv33([bad,row33(2,mode=bad[10])]))
        # No returned path required for observed use of a complete occupancy map.
        s=report.summarize(report.read_rows(csv33([row33(1,tactical_measured_occupancy_used=1),row33(2)])))
        self.assertEqual(s['target_ground_diagnostics']['measured_occupancy_used'],1)
        self.assertEqual(s['target_ground_diagnostics']['low_airborne_returned'],0)

    def test_schema7_request_inspected_and_nearby_bounds(self):
        large = row33(1,crowd_request_observations=1,crowd_request_inspected=512,
                      crowd_request_nearby=64)
        self.assertEqual(len(report.read_rows(csv33([large,row33(2)]))),2)
        for kwargs in (dict(crowd_request_observations=1,crowd_request_inspected=513),
                       dict(crowd_request_observations=1,crowd_request_inspected=128,crowd_request_nearby=65),
                       dict(crowd_goal_observations=1,crowd_goal_inspected=2)):
            with self.assertRaises(ValueError):
                report.read_rows(csv33([row33(1,**kwargs),row33(2)]))

    def test_old_schema6_remains_distinct(self):
        old=report.read_rows(csv32([row32(1),row32(2)]))
        s=report.summarize(old,expected_schema=6)
        self.assertNotIn('target_ground_diagnostics',s)
        with self.assertRaises(ValueError): report.summarize(old,expected_schema=7)

    @unittest.skipUnless(shutil.which('java') and shutil.which('javac'), 'a JDK is required for Java recorder contract')
    def test_java_phase33_recorder_target_assessment_contract(self):
        source=TOOLS.parent/'src/main/java/com/mentality/tacticalflow/diagnostics/Capture.java'
        with tempfile.TemporaryDirectory() as d:
            fixture=Path(d)/'RecorderPhase33Fixture.java'
            fixture.write_text('''
import com.mentality.tacticalflow.diagnostics.Capture;
import java.io.OutputStreamWriter;
public class RecorderPhase33Fixture {
  public static void main(String[] args) throws Exception {
    Capture c = new Capture(20,Integer.parseInt(args[0]),7);
    for(int i=0;i<20;i++) {
      long t=50_000_000L*i; c.beginTick(t);
      c.goalTick(); c.approachSample(1,7,Capture.Sector.FRONT,true);
      c.approachTargetGround(i%2==0);
      if (i==0) {
        for(var a:Capture.TargetAssessment.values()) c.tacticalTargetAssessment(a);
        c.tacticalAccepted(Capture.Kind.REPATH,Capture.Sector.LEFT,5500);
        c.tacticalSpliceReturned();
        c.tacticalLowAirborneReturned();
        c.tacticalMeasuredOccupancyUsed();
      }
      c.finishTick(t+1_000_000);
    }
    var out=new OutputStreamWriter(System.out); c.writeCsv(out); out.flush();
  }
}
''')
            subprocess.run(['javac','--release','17','-d',d,str(source),str(fixture)],capture_output=True,check=True)
            for mode,name in ((0,'off'),(1,'performance'),(2,'tactical')):
                out=subprocess.run(['java','-cp',d,'RecorderPhase33Fixture',str(mode)],capture_output=True,text=True,check=True)
                rows=report.read_rows(StringIO(out.stdout))
                s=report.summarize(rows,expected_ticks=20,expected_mode=name,expected_schema=7)
                self.assertEqual(len(rows[0]),len(report.PHASE33_HEADER))
                self.assertEqual(s['target_ground_diagnostics']['assessment_events'],8 if mode==2 else 0)
                self.assertEqual(s['target_ground_diagnostics']['low_airborne_returned'],int(mode==2))
                self.assertEqual(s['target_ground_diagnostics']['measured_occupancy_used'],int(mode==2))
                self.assertEqual(s['target_ground_diagnostics']['airborne_near_sample_fraction'],.5)


def row4combined(tick, *, mode=3, **columns):
    earlier={k:v for k,v in columns.items() if k not in report.PHASE4_COUNTERS}
    return row33(tick,mode=mode,**earlier)+[columns.get(c,0) for c in report.PHASE4_COUNTERS]


def csv4combined(rows):
    return StringIO(','.join(report.PHASE4_HEADER)+'\n'+'\n'.join(','.join(map(str,row)) for row in rows)+'\n')


def combined(**values):return {report.COMBINED_PREFIX+k:v for k,v in values.items()}


class Phase4Tests(unittest.TestCase):
    def test_exact_combined_partitions_and_old_header_mode_rejection(self):
        r=dict(zip(report.PHASE4_HEADER,row4combined(1)))
        r.update(flow_hits=3,tactical_attempts=3,tactical_accepted=1,tactical_splice_returned=1,tactical_fallbacks=2,searches=1,tactical_installed_right=1,tactical_installed_repath=1,tactical_held_right=1,tactical_progress_right=1,
                 **combined(shared_supplied=3,shared_handoff=2,shared_not_handed=1,shared_original_returned=2,shared_local_returned=1,shared_override_installed=1,shared_override_held=1,shared_override_progress=1,nested_flow_bypassed=1,nested_native_search_completed=1))
        report.validate_combined(r,1)
        for key,value in (('shared_supplied',2),('shared_not_handed',0),('shared_handoff',3),('shared_original_returned',1),('shared_local_returned',2),('nested_flow_bypassed',2),('nested_native_search_completed',2),('shared_override_progress',2)):
            with self.subTest(key=key),self.assertRaises(ValueError):report.validate_combined(dict(r,**combined(**{key:value})),1)
        with self.assertRaises(ValueError):report.read_rows(csv33([row33(1,mode=3),row33(2,mode=3)]))
        with self.assertRaises(ValueError):report.read_rows(csv4combined([row4combined(1,mode=2,**combined(shared_supplied=1)),row4combined(2,mode=2)]))
        with self.assertRaises(ValueError):report.read_rows(csv4combined([row4combined(1,tactical_installed_right=1,tactical_installed_repath=1,**combined(shared_override_installed=1)),row4combined(2)]))
        old=report.read_rows(csv33([row33(1),row33(2)]));self.assertNotIn('combined_diagnostics',report.summarize(old,expected_schema=7))
    @unittest.skipUnless(shutil.which('java') and shutil.which('javac'), 'a JDK is required for Java recorder contract')
    def test_actual_java_phase4_recording_contract_all_modes(self):
        source=TOOLS.parent/'src/main/java/com/mentality/tacticalflow/diagnostics/Capture.java'
        with tempfile.TemporaryDirectory() as d:
            fixture=Path(d)/'Recorder4.java'
            fixture.write_text(''' 
import com.mentality.tacticalflow.diagnostics.Capture;
import java.io.OutputStreamWriter;
import static com.mentality.tacticalflow.diagnostics.Capture.CombinedEvent.*;
public class Recorder4 {
  static void e(Capture c,Capture.CombinedEvent... events){for(var event:events)c.combined(event);}
  public static void main(String[] args) throws Exception {
    Capture c=new Capture(20,Integer.parseInt(args[0]),23);
    Object mob=new Object();
    for(int i=0;i<20;i++) {
      long t=50_000_000L*i;c.beginTick(t);c.goalTick();
      if(i==0){
        c.flowRoute(true,40);e(c,SHARED_SUPPLIED,SHARED_HANDOFF,SHARED_LOCAL_RETURNED);
        c.tacticalAccepted(Capture.Kind.REPATH,Capture.Sector.RIGHT,5500);c.tacticalSpliceReturned();
        c.tacticalInstalled(Capture.Kind.REPATH,Capture.Sector.RIGHT);e(c,SHARED_OVERRIDE_INSTALLED);
      }else if(i==1){c.tacticalHeld(Capture.Sector.RIGHT,true);e(c,SHARED_OVERRIDE_HELD,SHARED_OVERRIDE_PROGRESS);}
      else if(i==2){
        c.flowRoute(true,20);e(c,SHARED_SUPPLIED,SHARED_NOT_HANDED,SHARED_ORIGINAL_RETURNED);
        c.flowRoute(true,30);e(c,SHARED_SUPPLIED,SHARED_HANDOFF,SHARED_ORIGINAL_RETURNED);
        c.tacticalFallback(Capture.Kind.REPATH,Capture.TacticalFallback.NO_ROUTE,null,75);
      }else if(i==3){
        c.tacticalFallback(Capture.Kind.REPATH,Capture.TacticalFallback.NO_ROUTE,null,75);e(c,NESTED_FLOW_BYPASSED);
        c.beginRequest(Capture.Kind.REPATH,mob,t+1);c.beginSearch(mob,t+100,true);c.finishSearch(mob,t+200);c.finishRequest(Capture.Kind.REPATH,mob,t+300);
      }
      c.finishTick(t+1_000_000);
    }
    var out=new OutputStreamWriter(System.out);c.writeCsv(out);out.flush();
  }
}
''')
            subprocess.run(['javac','--release','17','-d',d,str(source),str(fixture)],capture_output=True,check=True)
            for mode,name in ((0,'off'),(1,'performance'),(2,'tactical'),(3,'combined')):
                out=subprocess.run(['java','-cp',d,'Recorder4',str(mode)],capture_output=True,text=True,check=True)
                rows=report.read_rows(StringIO(out.stdout));result=report.summarize(rows,expected_schema=23,expected_mode=name,expected_ticks=20)
                self.assertEqual(len(rows[0]),217);v=result['combined_diagnostics'];expected=int(mode==3)
                self.assertEqual(result['totals']['flow_hits'],3*int(mode in (1,3)))
                self.assertEqual(result['totals']['tactical_accepted'],int(mode in (2,3)))
                self.assertEqual(result['totals']['searches'],1);self.assertEqual(v['nested_native_search_completed'],expected)
                self.assertEqual(v['shared_supplied'],3*expected);self.assertEqual(v['shared_override_installed'],expected)
                self.assertEqual(v['same_request_override_and_installed_observed'],mode==3)


if __name__=='__main__': unittest.main()
