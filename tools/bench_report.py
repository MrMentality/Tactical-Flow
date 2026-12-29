#!/usr/bin/env python3
"""Summarize measured Tactical Flow Phase 1/2/2.1/3/3.1/3.2/3.3 CSV; never infer missing measurements."""
import argparse
import csv
import json
from math import ceil
from pathlib import Path
import sys


HEADER = 'tick,work_ns,start_requests,start_request_ns,repath_requests,repath_request_ns,searches,search_ns,eligible_goal_ticks,start_offset_ns'.split(',')
COUNTERS = HEADER[2:9]
FLOW_COUNTERS = 'flow_hits,flow_fallbacks,flow_builds_started,flow_builds_completed,flow_build_work,flow_build_ns,flow_route_ns'.split(',')
PHASE2_HEADER = HEADER + ['mode'] + FLOW_COUNTERS
GEOMETRY_COUNTERS = 'flow_geometry_started,flow_geometry_completed,flow_geometry_reused,flow_goal_obsolete'.split(',')
FALLBACK_COUNTERS = 'flow_fallback_unsupported,flow_fallback_target_or_range,flow_fallback_waiting,flow_fallback_budget,flow_fallback_no_route,flow_fallback_validation,flow_fallback_error'.split(',')
PHASE21_COUNTERS = GEOMETRY_COUNTERS + FALLBACK_COUNTERS
PHASE21_HEADER = PHASE2_HEADER + PHASE21_COUNTERS
SECTORS = ('front', 'left', 'right', 'rear', 'unknown')
TACTICAL_ROUTE_COUNTERS = ['tactical_attempts','tactical_accepted','tactical_fallbacks','tactical_route_ns']
TACTICAL_CHOICE_COUNTERS = ['tactical_choice_'+s for s in SECTORS]
TACTICAL_FALLBACK_COUNTERS = ['tactical_fallback_'+s for s in
    ('unsupported','close_or_direct','cooldown_or_stable','budget','no_route','validation','error')]
TACTICAL_COUNTERS = TACTICAL_ROUTE_COUNTERS + TACTICAL_CHOICE_COUNTERS + TACTICAL_FALLBACK_COUNTERS
APPROACH_COUNTERS = ['approach_'+s for s in SECTORS]
CLOSE_COUNTERS = ['close_'+s for s in SECTORS]
OCCUPANCY_COUNTERS = ['approach_targets_sampled','approach_targets_two_plus','approach_targets_three_plus',
    'approach_targets_four','approach_occupancy_dropped_samples']
ATTACK_COUNTERS = ['attack_attempt_'+s for s in SECTORS]
ATTACK_SUCCESS_COUNTERS = ['attack_success_'+s for s in SECTORS]
FIRST_ATTACK_COUNTERS = ['first_attack_'+s for s in SECTORS]
PRE_ATTACK_NEAR_COUNTERS = ['pre_attack_near_'+s for s in SECTORS]
PRE_ATTACK_CLOSE_COUNTERS = ['pre_attack_close_'+s for s in SECTORS]
BEHAVIOR_COUNTERS = (APPROACH_COUNTERS + CLOSE_COUNTERS + OCCUPANCY_COUNTERS + ATTACK_COUNTERS +
                     ATTACK_SUCCESS_COUNTERS + FIRST_ATTACK_COUNTERS + ['first_attack_dropped_samples'] +
                     PRE_ATTACK_NEAR_COUNTERS + PRE_ATTACK_CLOSE_COUNTERS + ['pre_attack_position_dropped_samples'])
PHASE3_COUNTERS = TACTICAL_COUNTERS + BEHAVIOR_COUNTERS
PHASE3_HEADER = PHASE21_HEADER + PHASE3_COUNTERS
TACTICAL_STAGE_COUNTERS = ['tactical_'+stage+'_'+field for stage in ('start','repath')
                           for field in ('attempts','returned','fallbacks','budget','unsupported')]
TACTICAL_UNSUPPORTED_COUNTERS = ['tactical_unsupported_'+reason for reason in (
    'identity','target_state','mob_state','mob_shape','height','range_or_tolerance','navigation_flags',
    'visibility_unknown','visibility_negative','endpoint','original_path','other')]
TACTICAL_INSTALL_KIND_COUNTERS = ['tactical_installed_start','tactical_installed_repath']
TACTICAL_INSTALL_COUNTERS = ['tactical_installed_'+s for s in SECTORS]
TACTICAL_HELD_COUNTERS = ['tactical_held_'+s for s in SECTORS]
TACTICAL_PROGRESS_COUNTERS = ['tactical_progress_'+s for s in SECTORS]
TACTICAL_PASSED_COUNTERS = ['tactical_waypoint_passed_'+s for s in SECTORS]
PHASE31_COUNTERS = (TACTICAL_STAGE_COUNTERS + TACTICAL_UNSUPPORTED_COUNTERS + ['tactical_no_route_original'] +
                    TACTICAL_INSTALL_KIND_COUNTERS + TACTICAL_INSTALL_COUNTERS + TACTICAL_HELD_COUNTERS +
                    TACTICAL_PROGRESS_COUNTERS + TACTICAL_PASSED_COUNTERS +
                    ['tactical_pressure_direct','tactical_splice_returned','tactical_speculative_returned',
                     'tactical_cached_start_requests','tactical_cached_repath_requests'])
PHASE31_HEADER = PHASE3_HEADER + PHASE31_COUNTERS
CROWD_FIELDS = ('observations','inspected','nearby','blocked','truncated','observe_ns','invalid')
CROWD_COUNTERS = ['crowd_'+source+'_'+field for source in ('goal','request') for field in CROWD_FIELDS]
CLOSE_STAGE_COUNTERS = ['tactical_close_'+stage+'_required' for stage in ('start','repath')]
CLOSE_COST_COUNTERS = ['tactical_close_'+stage+'_ns' for stage in ('start','repath')]
PRESSURE_OVERRIDE_COUNTERS = ['tactical_pressure_override_'+stage for stage in ('start','repath')]
CLOSE_RETURN_COUNTERS = ['tactical_close_bypass_returned_'+stage for stage in ('start','repath')]
CLOSE_LIFECYCLE_COUNTERS = ['tactical_close_bypass_installed','tactical_close_bypass_held','tactical_close_bypass_progress']
KEPT_COUNTERS = ['tactical_kept_start','tactical_kept_repath','tactical_kept_close_start','tactical_kept_close_repath']
RETARGETED_COUNTERS = ['tactical_retargeted_start','tactical_retargeted_repath']
RETIRE_REASONS = ('target_invalid','target_changed','path_replaced','path_finished','close_direct',
                  'geometry_invalid','expired','blocked','other')
RETIRE_COUNTERS = ['tactical_retired_'+reason for reason in RETIRE_REASONS]
RETIRE_CLOSE_COUNTERS = ['tactical_retired_close_'+reason for reason in RETIRE_REASONS]
CLOSE_SKIP_REASONS = ('in_melee','no_blocker','motion_unproven','no_snapshot')
CLOSE_SKIP_COUNTERS = ['tactical_close_skip_'+stage+'_'+reason for stage in ('start','repath') for reason in CLOSE_SKIP_REASONS]
PHASE32_COUNTERS = (CROWD_COUNTERS + CLOSE_STAGE_COUNTERS + CLOSE_COST_COUNTERS + PRESSURE_OVERRIDE_COUNTERS
                    + CLOSE_RETURN_COUNTERS + CLOSE_LIFECYCLE_COUNTERS + KEPT_COUNTERS + RETARGETED_COUNTERS
                    + RETIRE_COUNTERS + RETIRE_CLOSE_COUNTERS + CLOSE_SKIP_COUNTERS)
PHASE32_HEADER = PHASE31_HEADER + PHASE32_COUNTERS
TACTICAL_TARGET_COUNTERS = ['tactical_target_'+reason for reason in (
    'grounded','low_airborne','reject_airborne','reject_partial_y','reject_medium_or_pose',
    'reject_endpoint','reject_floor','reject_other')]
APPROACH_GROUND_COUNTERS = ['approach_target_airborne','approach_target_grounded']
TACTICAL_ASSESSMENT_USE_COUNTERS = ['tactical_low_airborne_returned','tactical_measured_occupancy_used']
PHASE33_COUNTERS = TACTICAL_TARGET_COUNTERS + APPROACH_GROUND_COUNTERS + TACTICAL_ASSESSMENT_USE_COUNTERS
PHASE33_HEADER = PHASE32_HEADER + PHASE33_COUNTERS
COMBINED_PREFIX='combined_'
COMBINED_NAMES=('shared_supplied', 'shared_handoff', 'shared_not_handed', 'shared_original_returned', 'shared_local_returned', 'shared_retarget_returned', 'shared_override_installed', 'shared_override_held', 'shared_override_progress', 'nested_flow_bypassed', 'nested_native_search_completed')
PHASE4_COUNTERS=[COMBINED_PREFIX+n for n in COMBINED_NAMES]
PHASE4_HEADER=PHASE33_HEADER+PHASE4_COUNTERS
MODES = {0: 'off', 1: 'performance', 2: 'tactical', 3: 'combined'}
OCCUPANCY_TARGET_CAP = 32
FIRST_ATTACK_TABLE_CAP = 2048


def integer(s):
    if s is None or not s.isascii() or not s.isdecimal() or len(s) > 19:
        raise ValueError(f'not a nonnegative integer: {s!r}')
    value = int(s)
    if value > 2**63 - 1:
        raise ValueError('out of range')
    return value


def read_rows(f):
    r = csv.reader(f, strict=True)
    header = next(r, None)
    if header not in (HEADER, PHASE2_HEADER, PHASE21_HEADER, PHASE3_HEADER, PHASE31_HEADER, PHASE32_HEADER, PHASE33_HEADER, PHASE4_HEADER):
        raise ValueError('unexpected CSV header (expected Phase 1, Phase 2, Phase 2.1, Phase 3, Phase 3.1, Phase 3.2 Phase 3.3 or independent Phase 4 schema)')
    extended = header != HEADER
    phase3 = header in (PHASE3_HEADER, PHASE31_HEADER, PHASE32_HEADER, PHASE33_HEADER, PHASE4_HEADER)
    phase31 = header in (PHASE31_HEADER, PHASE32_HEADER, PHASE33_HEADER, PHASE4_HEADER)
    phase32 = header in (PHASE32_HEADER, PHASE33_HEADER, PHASE4_HEADER)
    phase33 = header in (PHASE33_HEADER,PHASE4_HEADER)
    extra = PHASE21_COUNTERS if header in (PHASE21_HEADER, PHASE3_HEADER, PHASE31_HEADER, PHASE32_HEADER, PHASE33_HEADER, PHASE4_HEADER) else []
    first_attack_total = 0
    combined_returns=combined_installs=0
    rows = []
    for i, rec in enumerate(r, 1):
        if i > 12000:
            raise ValueError('capture exceeds 12000 ticks')
        if len(rec) != len(header):
            raise ValueError(f'row {i}: incorrect number of columns')
        row = dict(zip(header, map(integer, rec)))
        if row['tick'] != i:
            raise ValueError(f'row {i}: missing, duplicate or reordered tick')
        if ((i == 1 and row['start_offset_ns'] != 0)
                or (i > 1 and row['start_offset_ns'] <= rows[-1]['start_offset_ns'])):
            raise ValueError(f'row {i}: invalid start_offset_ns')
        if i > 1 and row['start_offset_ns'] - rows[-1]['start_offset_ns'] < rows[-1]['work_ns']:
            raise ValueError(f'row {i}: previous tick work exceeds time between tick starts')
        for count, duration in [('start_requests', 'start_request_ns'), ('repath_requests', 'repath_request_ns'), ('searches', 'search_ns')]:
            if row[count] == 0 and row[duration] != 0:
                raise ValueError(f'row {i}: {duration} without {count}')
        if extended:
            mode = row['mode']
            if mode not in MODES or (mode == 2 and not phase3) or (mode == 3 and header != PHASE4_HEADER):
                raise ValueError(f'row {i}: unknown Phase 2 mode {mode}')
            if i > 1 and rows[-1]['mode'] != mode:
                raise ValueError(f'row {i}: mode changed during capture')
            if mode not in (1,3) and any(row[c] for c in FLOW_COUNTERS + extra):
                raise ValueError(f'row {i}: flow activity outside Performance mode')
            if row['flow_hits'] + row['flow_fallbacks'] == 0 and row['flow_route_ns'] != 0:
                raise ValueError(f'row {i}: route time without a measured flow hit or fallback')
            if extra and sum(row[c] for c in FALLBACK_COUNTERS) != row['flow_fallbacks']:
                raise ValueError(f'row {i}: fallback reason histogram does not match fallback count')
            # Field work and successful publication may occur in different ticks;
            # do not require completed<=started or nonzero starts for build time.
            # Route timings can nest in other timings; don't add them together.
        if phase3:
            if row['mode'] not in (2,3) and any(row[c] for c in TACTICAL_COUNTERS):
                raise ValueError(f'row {i}: tactical decisions outside Tactical mode')
            if row['tactical_attempts'] != row['tactical_accepted'] + row['tactical_fallbacks']:
                raise ValueError(f'row {i}: tactical outcomes do not partition attempts')
            if sum(row[c] for c in TACTICAL_CHOICE_COUNTERS) != row['tactical_accepted']:
                raise ValueError(f'row {i}: tactical choice sectors do not match accepted paths')
            if sum(row[c] for c in TACTICAL_FALLBACK_COUNTERS) != row['tactical_fallbacks']:
                raise ValueError(f'row {i}: tactical fallback reasons do not match fallbacks')
            if row['tactical_attempts'] == 0 and row['tactical_route_ns'] != 0:
                raise ValueError(f'row {i}: tactical route time without attempts')
            if sum(row[c] for c in APPROACH_COUNTERS) > row['eligible_goal_ticks']:
                raise ValueError(f'row {i}: near positions exceed eligible goal callbacks')
            for sector in SECTORS:
                if row['close_'+sector] > row['approach_'+sector]:
                    raise ValueError(f'row {i}: close samples exceed near samples')
                if (row['pre_attack_near_'+sector] > row['approach_'+sector] or
                        row['pre_attack_close_'+sector] > min(row['close_'+sector],row['pre_attack_near_'+sector])):
                    raise ValueError(f'row {i}: pre-first-attack positions exceed measured positions')
                if (row['attack_success_'+sector] > row['attack_attempt_'+sector] or
                        row['first_attack_'+sector] > row['attack_attempt_'+sector]):
                    raise ValueError(f'row {i}: attack successes/first pairs exceed recorded attempts')
            target_counts = [row[c] for c in OCCUPANCY_COUNTERS[:4]]
            if target_counts != sorted(target_counts, reverse=True) or target_counts[0] > OCCUPANCY_TARGET_CAP:
                raise ValueError(f'row {i}: invalid per-target occupancy histogram')
            if sum(target_counts) + row['approach_occupancy_dropped_samples'] > sum(row[c] for c in APPROACH_COUNTERS[:-1]):
                raise ValueError(f'row {i}: occupied sectors exceed known near-position samples')
            first_attacks = sum(row[c] for c in FIRST_ATTACK_COUNTERS)
            if first_attacks + row['first_attack_dropped_samples'] > sum(row[c] for c in ATTACK_COUNTERS):
                raise ValueError(f'row {i}: first-pair counters exceed attack attempts')
            if sum(row[c] for c in PRE_ATTACK_NEAR_COUNTERS) + row['pre_attack_position_dropped_samples'] > sum(row[c] for c in APPROACH_COUNTERS):
                raise ValueError(f'row {i}: pre-first-attack counters exceed near positions')
            first_attack_total += first_attacks
            if first_attack_total > FIRST_ATTACK_TABLE_CAP:
                raise ValueError(f'row {i}: first-attack table bound exceeded')
        if phase31:
            if row['mode'] not in (2,3) and any(row[c] for c in PHASE31_COUNTERS):
                raise ValueError(f'row {i}: tactical lifecycle outside Tactical mode')
            for stage in ('start','repath'):
                prefix = 'tactical_'+stage+'_'
                if row[prefix+'attempts'] != row[prefix+'returned']+row[prefix+'fallbacks']:
                    raise ValueError(f'row {i}: inconsistent {stage} tactical outcomes')
                if row[prefix+'budget']+row[prefix+'unsupported'] > row[prefix+'fallbacks']:
                    raise ValueError(f'row {i}: {stage} budget/unsupported counts exceed fallbacks')
                if row['tactical_cached_'+stage+'_requests'] > row[prefix+'attempts']:
                    raise ValueError(f'row {i}: cached {stage} opportunities exceed tactical attempts')
            for stage_field, overall in (
                ('attempts','tactical_attempts'),('returned','tactical_accepted'),
                ('fallbacks','tactical_fallbacks'),('budget','tactical_fallback_budget'),('unsupported','tactical_fallback_unsupported')
            ):
                if row['tactical_start_'+stage_field]+row['tactical_repath_'+stage_field] != row[overall]:
                    raise ValueError(f'row {i}: START/REPATH counts do not match {overall}')
            if sum(row[c] for c in TACTICAL_UNSUPPORTED_COUNTERS) != row['tactical_fallback_unsupported']:
                raise ValueError(f'row {i}: unsupported detail histogram does not match unsupported count')
            if row['tactical_no_route_original'] > row['tactical_fallback_no_route']:
                raise ValueError(f'row {i}: original-path no_route subset exceeds no_route')
            if sum(row[c] for c in TACTICAL_INSTALL_KIND_COUNTERS) != sum(row[c] for c in TACTICAL_INSTALL_COUNTERS):
                raise ValueError(f'row {i}: installed kind/sector counts disagree')
            if any(row['tactical_progress_'+sector] > row['tactical_held_'+sector] for sector in SECTORS):
                raise ValueError(f'row {i}: progress exceeds held goal-tick samples')
            if row['tactical_pressure_direct'] > row['tactical_fallback_close_or_direct']:
                raise ValueError(f'row {i}: pressure direct count exceeds close/direct fallbacks')
            if row['tactical_splice_returned']+row['tactical_speculative_returned'] != row['tactical_accepted']:
                raise ValueError(f'row {i}: splice/speculative mechanisms do not partition returned paths')
            # Returned, confirmed install and held/waypoint observations can span
            # tick or capture boundaries. Never assert install <= returned here.
        if phase32:
            if row['mode'] not in (2,3) and any(row[c] for c in PHASE32_COUNTERS):
                raise ValueError(f'row {i}: crowd routing telemetry outside Tactical mode')
            for source in ('goal','request'):
                p='crowd_'+source+'_'
                observed=row[p+'observations']
                if (row[p+'nearby'] > row[p+'inspected'] or row[p+'blocked'] > observed or
                        row[p+'truncated'] > observed or (source == 'goal' and row[p+'blocked'])):
                    raise ValueError(f'row {i}: impossible crowd observation partition')
                if not observed and any(row[p+field] for field in ('inspected','nearby','blocked','truncated','observe_ns')):
                    raise ValueError(f'row {i}: crowd counts/time without valid observations')
            for stage in ('start','repath'):
                required=row['tactical_close_'+stage+'_required']
                if required > row['tactical_'+stage+'_attempts'] or row['tactical_pressure_override_'+stage] > row['tactical_'+stage+'_attempts']:
                    raise ValueError(f'row {i}: close/pressure decisions exceed natural {stage} attempts')
                if not required and row['tactical_close_'+stage+'_ns']:
                    raise ValueError(f'row {i}: close decision time without required reroute')
                if row['tactical_close_bypass_returned_'+stage] > row['tactical_'+stage+'_returned']:
                    raise ValueError(f'row {i}: close bypass returns exceed {stage} returned alternatives')
                if row['tactical_retargeted_'+stage] > row['tactical_'+stage+'_returned']:
                    raise ValueError(f'row {i}: retargeted rebuilt paths exceed {stage} returned alternatives')
                if row['tactical_kept_close_'+stage] > row['tactical_kept_'+stage]:
                    raise ValueError(f'row {i}: retained close paths exceed retained paths')
                if sum(row['tactical_close_skip_'+stage+'_'+reason] for reason in CLOSE_SKIP_REASONS) > row['tactical_'+stage+'_fallbacks']:
                    raise ValueError(f'row {i}: close-gate skips exceed {stage} fallbacks')
            if sum(row[c] for c in CLOSE_SKIP_COUNTERS) > row['tactical_fallback_close_or_direct']:
                raise ValueError(f'row {i}: close-gate skip reasons exceed close/direct fallbacks')
            if row['tactical_close_bypass_installed'] > sum(row[c] for c in TACTICAL_INSTALL_KIND_COUNTERS):
                raise ValueError(f'row {i}: confirmed close installs exceed confirmed installations')
            if row['tactical_close_bypass_held'] > sum(row[c] for c in TACTICAL_HELD_COUNTERS):
                raise ValueError(f'row {i}: close-held samples exceed held samples')
            if row['tactical_close_bypass_progress'] > min(row['tactical_close_bypass_held'],sum(row[c] for c in TACTICAL_PROGRESS_COUNTERS)):
                raise ValueError(f'row {i}: close progression exceeds held/progress samples')
            if any(row['tactical_retired_close_'+reason] > row['tactical_retired_'+reason] for reason in RETIRE_REASONS):
                raise ValueError(f'row {i}: close token retirements exceed retirements')
            # Kept identity is outside attempts; retirement can end a pending or
            # already installed token from outside the capture. No false lifecycle balances.
        if phase33:
            if (row['crowd_request_inspected'] > 512*row['crowd_request_observations'] or
                    row['crowd_request_nearby'] > 64*row['crowd_request_observations'] or
                    row['crowd_goal_inspected'] > row['crowd_goal_observations']):
                raise ValueError(f'row {i}: Phase 3.3 crowd scan bound exceeded')
            if row['mode'] not in (2,3) and any(row[c] for c in TACTICAL_TARGET_COUNTERS + TACTICAL_ASSESSMENT_USE_COUNTERS):
                raise ValueError(f'row {i}: target assessment outside Tactical mode')
            if sum(row[c] for c in APPROACH_GROUND_COUNTERS) != sum(row[c] for c in APPROACH_COUNTERS):
                raise ValueError(f'row {i}: target ground-state samples do not partition near positions')
            if row['tactical_low_airborne_returned'] > min(row['tactical_target_low_airborne'],row['tactical_accepted']):
                raise ValueError(f'row {i}: low-airborne alternatives exceed low-airborne admissions or returned paths')
            # Target assessments can also arise from validation/retention paths;
            # do not reconstruct an attempt/fallback partition without a guarantee.
        if header==PHASE4_HEADER:
            validate_combined(row,i)
            combined_returns += row[COMBINED_PREFIX+'shared_local_returned']+row[COMBINED_PREFIX+'shared_retarget_returned']
            combined_installs += row[COMBINED_PREFIX+'shared_override_installed']
            if combined_installs>combined_returns:
                raise ValueError(f'row {i}: exact shared override installation exceeds same-capture returns')
        rows.append(row)
    if len(rows) < 2:
        raise ValueError('at least two consecutive tick starts required to calculate TPS')
    return rows


def validate_combined(row,i):
    v=lambda key:row[COMBINED_PREFIX+key]
    if row['mode']!=3:
        if any(row[c] for c in PHASE4_COUNTERS):raise ValueError(f'row {i}: Combined attribution outside Combined mode')
        return
    supplied=v('shared_supplied');handoff=v('shared_handoff');overrides=v('shared_local_returned')+v('shared_retarget_returned')
    if supplied!=row['flow_hits'] or supplied!=handoff+v('shared_not_handed') or supplied!=v('shared_original_returned')+overrides:
        raise ValueError(f'row {i}: supplied shared paths require exact handoff and terminal partitions')
    if overrides>handoff or handoff-overrides>row['tactical_fallbacks'] or handoff+v('nested_flow_bypassed')>row['tactical_attempts']:
        raise ValueError(f'row {i}: handoff/nested search exceeds actual independent Tactical attempts')
    retargets=sum(row[c] for c in RETARGETED_COUNTERS)
    if overrides>row['tactical_splice_returned'] or v('shared_retarget_returned')>retargets or v('shared_local_returned')>row['tactical_splice_returned']-retargets:
        raise ValueError(f'row {i}: shared overrides exceed exact local/retarget returned paths')
    if v('shared_override_installed')>sum(row[c] for c in TACTICAL_INSTALL_KIND_COUNTERS) or v('shared_override_held')>sum(row[c] for c in TACTICAL_HELD_COUNTERS):
        raise ValueError(f'row {i}: exact shared override token observations exceed installations/held routes')
    if v('shared_override_progress')>min(v('shared_override_held'),sum(row[c] for c in TACTICAL_PROGRESS_COUNTERS)):
        raise ValueError(f'row {i}: exact shared override progress exceeds held/progress observations')
    if v('nested_native_search_completed')>min(v('nested_flow_bypassed'),row['searches']):
        raise ValueError(f'row {i}: completed nested native solver lacks explicit flow exclusion or actual solver measurement')


def capture_mode(rows):
    return MODES[rows[0]['mode']] if 'mode' in rows[0] else 'legacy'


def capture_schema(rows):
    if 'combined_shared_supplied' in rows[0]:
        return 23
    if 'tactical_target_grounded' in rows[0]:
        return 7
    if 'crowd_goal_observations' in rows[0]:
        return 6
    if 'tactical_start_attempts' in rows[0]:
        return 5
    if 'tactical_attempts' in rows[0]:
        return 4
    if 'flow_geometry_started' in rows[0]:
        return 3
    return 2 if 'mode' in rows[0] else 1


def flow_diagnostics(window, sums):
    """Describe measured cache/routing work without reconstructing field lifecycles.

    A capture/window may start or end midway through a job. 'Starts minus
    completions' is signed and not a count of cancellations; aggregate work
    without an observed hit may still be useful *after* this window.
    """
    n = len(window)
    hits, fallbacks = sums['flow_hits'], sums['flow_fallbacks']
    attempts = hits + fallbacks
    starts, completions = sums['flow_builds_started'], sums['flow_builds_completed']
    phase21 = 'flow_geometry_started' in sums
    build_ns, route_ns = sums['flow_build_ns'], sums['flow_route_ns']
    build_work = sums['flow_build_work']

    def first_tick(counter):
        return next((row['tick'] for row in window if row[counter]), None)

    activity_without_hits = not hits and bool(starts or completions or build_ns or build_work
                                              or any(sums.get(key, 0) for key in GEOMETRY_COUNTERS))
    observations = []
    if attempts and not hits:
        observations.append('all observed low-level flow attempts fell back to Vanilla')
    if activity_without_hits:
        observations.append('observed field activity without any in-window shared Path substitution; future benefit outside this window is unknown')
    if starts != completions:
        meaning = 'goal-solve starts and full BFS completions' if phase21 else 'field starts and publications'
        observations.append(f'{meaning} differ; the capture may include unfinished, discarded or carry-in work, exact cancellation count is unknown')
    result = {
        'hit_fraction': hits/attempts if attempts else None,
        'fallback_fraction': fallbacks/attempts if attempts else None,
        'first_build_start_tick': first_tick('flow_builds_started'),
        'first_hit_tick': first_tick('flow_hits'),
        'first_fallback_tick': first_tick('flow_fallbacks'),
        'build_work_per_tick': build_work/n,
        'build_ms_per_tick': build_ns/n/1e6,
        'route_ms_per_tick': route_ns/n/1e6,
        'route_ms_per_attempt': route_ns/attempts/1e6 if attempts else None,
        'route_attempt_ticks': sum(bool(row['flow_hits'] or row['flow_fallbacks']) for row in window),
        'build_activity_ticks': sum(bool(row['flow_builds_started'] or row['flow_builds_completed']
                                         or row['flow_build_ns'] or row['flow_build_work']
                                         or any(row.get(c,0) for c in GEOMETRY_COUNTERS)) for row in window),
        'build_activity_without_observed_hits': activity_without_hits,
        'observed_build_ns_in_window_without_hits': build_ns if not hits else None,
        'observed_build_work_in_window_without_hits': build_work if not hits else None,
        'canceled_builds': None,
        'observations': observations,
    }
    if not phase21:
        result.update(
            observed_publications_per_observed_start=completions/starts if starts else None,
            observed_starts_minus_publications=starts-completions,
            first_publication_tick=first_tick('flow_builds_completed'),
        )
    else:
        # Partial BFS routes may already be usable; a hit need not follow
        # full exhaustion. Keep these labels deliberately different from
        # Phase 2 publication counters, so revision comparisons don't conflate them.
        result.update(
            observed_full_goal_completions_per_observed_start=completions/starts if starts else None,
            observed_goal_starts_minus_full_completions=starts-completions,
            first_full_goal_completion_tick=first_tick('flow_builds_completed'),
        )
        geometry_starts = sums['flow_geometry_started']
        geometry_completes = sums['flow_geometry_completed']
        reason_counts = {c.removeprefix('flow_fallback_'): sums[c] for c in FALLBACK_COUNTERS}
        result['fallback_reasons'] = {
            'counts': reason_counts,
            'fractions_of_fallbacks': {key: count/fallbacks if fallbacks else None for key,count in reason_counts.items()},
        }
        result['geometry'] = {
            'observed_starts_minus_completions': geometry_starts-geometry_completes,
            'observed_completions_per_observed_start': geometry_completes/geometry_starts if geometry_starts else None,
            'first_geometry_start_tick': first_tick('flow_geometry_started'),
            'first_geometry_completion_tick': first_tick('flow_geometry_completed'),
            'goal_solves_with_reused_geometry': sums['flow_geometry_reused'],
            'first_geometry_reuse_tick': first_tick('flow_geometry_reused'),
            'obsolete_goal_generations_observed': sums['flow_goal_obsolete'],
        }
    return result


def sector_summary(sums, prefix):
    counts = {s: sums[prefix+s] for s in SECTORS}
    known = sum(counts[s] for s in SECTORS[:-1])
    return dict(counts=counts,total=sum(counts.values()),known=known,
                fractions_of_known={s: counts[s]/known if known else None for s in SECTORS[:-1]},
                flank_or_rear_fraction=(counts['left']+counts['right']+counts['rear'])/known if known else None)


def tactical_diagnostics(window, sums):
    def first_tick(keys):
        return next((row['tick'] for row in window if any(row[c] for c in keys)),None)
    attempts, accepted = sums['tactical_attempts'], sums['tactical_accepted']
    fallbacks = sums['tactical_fallbacks']
    reasons = {k.removeprefix('tactical_fallback_'): sums[k] for k in TACTICAL_FALLBACK_COUNTERS}
    near = sector_summary(sums,'approach_')
    close = sector_summary(sums,'close_')
    pre_near = sector_summary(sums,'pre_attack_near_')
    pre_close = sector_summary(sums,'pre_attack_close_')
    attack = sector_summary(sums,'attack_attempt_')
    success = sector_summary(sums,'attack_success_')
    first = sector_summary(sums,'first_attack_')
    target_ticks = sums['approach_targets_sampled']
    behavior_flags=[]
    if not near['known']:
        behavior_flags.append('no known measured near-player approach positions')
    if not attack['known']:
        behavior_flags.append('no known observed Vanilla tryAttack attempts')
    if sums['approach_occupancy_dropped_samples']:
        behavior_flags.append('per-tick occupancy target capacity reached; occupancy incomplete')
    if sums['first_attack_dropped_samples']:
        behavior_flags.append('first-attack deduplication dropped events; first-pair counts incomplete')
    if sums['pre_attack_position_dropped_samples']:
        behavior_flags.append('pre-first-attack position classification dropped events; approach subset incomplete')
    return dict(
        attempts=attempts,accepted=accepted,fallbacks=fallbacks,
        accepted_fraction=accepted/attempts if attempts else None,
        fallback_fraction=fallbacks/attempts if attempts else None,
        route_ms_per_tick=sums['tactical_route_ns']/len(window)/1e6,
        route_ms_per_attempt=sums['tactical_route_ns']/attempts/1e6 if attempts else None,
        chosen_waypoint_sectors=sector_summary(sums,'tactical_choice_'),
        fallback_reasons=dict(counts=reasons,fractions_of_fallbacks={k:v/fallbacks if fallbacks else None for k,v in reasons.items()}),
        near_position_samples=near,close_position_samples=close,
        pre_first_attack_near_position_samples=pre_near,pre_first_attack_close_position_samples=pre_close,
        pre_attack_position_dropped_events=sums['pre_attack_position_dropped_samples'],
        attack_attempts=attack,attack_returned_true=success,
        attack_return_true_fraction=success['total']/attack['total'] if attack['total'] else None,
        first_observed_attacker_target_pairs=first,
        first_attack_pair_dropped_events=sums['first_attack_dropped_samples'],
        occupancy=dict(target_ticks_with_known_samples=target_ticks,
                       two_plus_sector_target_ticks=sums['approach_targets_two_plus'],
                       three_plus_sector_target_ticks=sums['approach_targets_three_plus'],
                       all_four_sector_target_ticks=sums['approach_targets_four'],
                       two_plus_sector_fraction=sums['approach_targets_two_plus']/target_ticks if target_ticks else None,
                       three_plus_sector_fraction=sums['approach_targets_three_plus']/target_ticks if target_ticks else None,
                       all_four_sector_fraction=sums['approach_targets_four']/target_ticks if target_ticks else None,
                       dropped_samples=sums['approach_occupancy_dropped_samples']),
        first_accepted_tick=first_tick(['tactical_accepted']),
        first_near_sample_tick=first_tick(APPROACH_COUNTERS),
        first_close_sample_tick=first_tick(CLOSE_COUNTERS),
        first_attack_attempt_tick=first_tick(ATTACK_COUNTERS),
        first_returned_true_tick=first_tick(ATTACK_SUCCESS_COUNTERS),
        behavior_flags=behavior_flags,
    )


def tactical_lifecycle(window, sums):
    """Describe measured path decisions and later live observations, not reconstructed lifecycles."""
    def first_tick(keys):
        return next((row['tick'] for row in window if any(row[c] for c in keys)),None)
    stages = {}
    for stage in ('start','repath'):
        prefix='tactical_'+stage+'_'
        values={key:sums[prefix+key] for key in ('attempts','returned','fallbacks','budget','unsupported')}
        values['returned_fraction']=values['returned']/values['attempts'] if values['attempts'] else None
        values['budget_fraction_of_attempts']=values['budget']/values['attempts'] if values['attempts'] else None
        values['cached_path_opportunities']=sums['tactical_cached_'+stage+'_requests']
        values['first_cached_opportunity_tick']=first_tick(['tactical_cached_'+stage+'_requests'])
        values['first_attempt_tick']=first_tick([prefix+'attempts'])
        values['first_returned_tick']=first_tick([prefix+'returned'])
        stages[stage]=values
    unsupported_count=sums['tactical_fallback_unsupported']
    details={k.removeprefix('tactical_unsupported_'):sums[k] for k in TACTICAL_UNSUPPORTED_COUNTERS}
    installed=sector_summary(sums,'tactical_installed_')
    held=sector_summary(sums,'tactical_held_')
    progress=sector_summary(sums,'tactical_progress_')
    passed=sector_summary(sums,'tactical_waypoint_passed_')
    returned=sums['tactical_accepted']
    observations=[]
    if returned and not installed['total']:
        observations.append('returned tactical paths but no confirmed installation event in this window; installation may be outside the window')
    if held['total'] and not progress['total']:
        observations.append('held tactical path samples but no observed forward node-index progression in this window')
    if stages['start']['budget']:
        observations.append('some initial START searches were denied by admission budget; stage totals are not per-mob fairness evidence')
    if returned == 0 and held['total']:
        observations.append('a held path may carry into the window without a new returned alternative')
    return dict(
        request_stages=stages,
        low_level_returned=returned,
        returned_by_mechanism=dict(local_splice=sums['tactical_splice_returned'],native_speculative=sums['tactical_speculative_returned']),
        pressure_cohort_direct_events=sums['tactical_pressure_direct'],
        confirmed_installations=installed,
        confirmed_installations_by_stage=dict(start=sums['tactical_installed_start'],repath=sums['tactical_installed_repath']),
        held_path_goal_tick_samples=held,
        node_index_progress_samples=progress,
        waypoint_index_pass_events=passed,
        observed_returned_minus_installed=returned-installed['total'],
        confirmed_installations_per_observed_return=installed['total']/returned if returned else None,
        first_installed_tick=first_tick(TACTICAL_INSTALL_COUNTERS),
        first_held_tick=first_tick(TACTICAL_HELD_COUNTERS),
        first_node_progress_tick=first_tick(TACTICAL_PROGRESS_COUNTERS),
        first_waypoint_pass_tick=first_tick(TACTICAL_PASSED_COUNTERS),
        unsupported_detail=dict(counts=details,fractions_of_unsupported={k:v/unsupported_count if unsupported_count else None for k,v in details.items()}),
        original_direct_path_no_route_events=sums['tactical_no_route_original'],
        actual_unique_completed_tactical_paths=None,
        actual_physical_waypoint_arrivals=None,
        observations=observations,
    )


def crowd_diagnostics(window,sums):
    """Describe measured local snapshots and observed token events, not reconstructed mob lifecycles."""
    def first_tick(keys):
        return next((row['tick'] for row in window if any(row[c] for c in keys)),None)
    observed={}
    observations=[]
    for source in ('goal','request'):
        p='crowd_'+source+'_'
        n=sums[p+'observations']
        observed[source]=dict(
            observations=n,inspected_candidates=sums[p+'inspected'],nearby_relevant_samples=sums[p+'nearby'],
            nearby_per_observation=sums[p+'nearby']/n if n else None,
            blocked_classifications=sums[p+'blocked'] if source=='request' else None,
            blocked_fraction=sums[p+'blocked']/n if n and source=='request' else None,
            truncated_observations=sums[p+'truncated'],invalid_instrumentation_events=sums[p+'invalid'],
            observed_ms=sums[p+'observe_ns']/1e6,observed_ms_per_tick=sums[p+'observe_ns']/len(window)/1e6,
            observed_ms_per_observation=sums[p+'observe_ns']/n/1e6 if n else None,
        )
        if sums[p+'truncated']:
            observations.append(f'{source}: bounded crowd snapshots were truncated; samples do not represent all nearby entities')
        if sums[p+'invalid']:
            observations.append(f'{source}: invalid instrumentation events were not treated as actual crowd observations')
    close={}
    for stage in ('start','repath'):
        n=sums['tactical_close_'+stage+'_required']
        close[stage]=dict(
            close_reroute_required=n,returned_close_bypass=sums['tactical_close_bypass_returned_'+stage],
            pressure_cohort_overrides=sums['tactical_pressure_override_'+stage],
            close_decision_ms=sums['tactical_close_'+stage+'_ns']/1e6,
            close_decision_ms_per_required=sums['tactical_close_'+stage+'_ns']/n/1e6 if n else None,
            existing_path_kept=sums['tactical_kept_'+stage],existing_close_path_kept=sums['tactical_kept_close_'+stage],
            rebuilt_path_retargeted=sums['tactical_retargeted_'+stage],
            close_gate_skip_reasons={reason:sums['tactical_close_skip_'+stage+'_'+reason] for reason in CLOSE_SKIP_REASONS},
        )
    returned=sum(sums[c] for c in CLOSE_RETURN_COUNTERS)
    required=sum(sums[c] for c in CLOSE_STAGE_COUNTERS)
    installed=sums['tactical_close_bypass_installed']
    held=sums['tactical_close_bypass_held']
    progress=sums['tactical_close_bypass_progress']
    if observed['request']['observations'] and observed['request']['blocked_classifications']==0:
        observations.append('no blocked-following classifications in observed natural requests; cannot assess blocked-follower behavior')
    if observed['request']['blocked_classifications'] and not required:
        observations.append('blocked followers observed, but no required close reroute in this window; distance/eligibility/timing also matter')
    if required and not returned:
        observations.append('required close reroutes were observed, but no returned close bypass in this window')
    if returned and not (installed or held):
        observations.append('returned close bypasses with no confirmed close installation or held sample in window; physical progress unproven')
    if held and not progress:
        observations.append('held close bypasses with no observed node-index advance in window')
    retire={reason:sums['tactical_retired_'+reason] for reason in RETIRE_REASONS}
    retire_close={reason:sums['tactical_retired_close_'+reason] for reason in RETIRE_REASONS}
    return dict(
        measured_crowd_sources=observed,close_decisions_by_stage=close,
        returned_close_bypass=returned,confirmed_close_installations=installed,
        close_held_goal_tick_samples=held,close_node_progress_samples=progress,
        first_close_required_tick=first_tick(CLOSE_STAGE_COUNTERS),
        first_close_returned_tick=first_tick(CLOSE_RETURN_COUNTERS),
        first_close_installed_tick=first_tick(['tactical_close_bypass_installed']),
        first_close_progress_tick=first_tick(['tactical_close_bypass_progress']),
        observed_retirements_by_reason=retire,observed_close_retirements_by_reason=retire_close,
        unique_blocked_followers=None,actual_physical_bypass_arrivals=None,
        observations=observations,
    )


def summarize(rows, warmup=0, expected_ticks=None, zombies=None, expected_mode=None, expected_schema=None):
    if expected_ticks is not None and len(rows) != expected_ticks:
        raise ValueError(f'partial/unexpected capture: {len(rows)} rows; expected {expected_ticks}')
    if not (0 <= warmup <= len(rows) - 2):
        raise ValueError('warm-up excludes too many rows or is negative')
    mode = capture_mode(rows)
    if expected_mode is not None and mode != expected_mode:
        raise ValueError(f'unexpected mode: {mode}; expected {expected_mode}')
    schema = capture_schema(rows)
    if expected_schema is not None and schema != expected_schema:
        raise ValueError(f'unexpected CSV schema: {schema}; expected {expected_schema}')
    extended = schema >= 2
    measured_flow_counters = FLOW_COUNTERS + (PHASE21_COUNTERS if schema >= 3 else []) if extended else []
    w = rows[warmup:]
    ns = sorted(row['work_ns'] for row in w)
    n = len(w)
    measured_tactical_counters = (PHASE3_COUNTERS if schema >= 4 else []) + (PHASE31_COUNTERS if schema >= 5 else []) + (PHASE32_COUNTERS if schema >= 6 else []) + (PHASE33_COUNTERS if schema >= 7 else [])+(PHASE4_COUNTERS if schema==23 else [])
    sums = {c: sum(row[c] for row in w) for c in COUNTERS + measured_flow_counters + measured_tactical_counters}
    active_core = sum(sums[c] for c in ['start_requests', 'repath_requests', 'searches', 'eligible_goal_ticks'])
    issues = []
    if zombies == 0 and (active_core or any(sums[c] for c in measured_flow_counters + measured_tactical_counters)):
        issues.append('empty fixture recorded eligible activity; inspect stray mobs or residual work')
    if zombies and sums['eligible_goal_ticks'] == 0:
        issues.append('no eligible melee-goal ticks: not a valid active pursuit comparison')
    if zombies and mode in ('legacy', 'off') and sums['searches'] == 0:
        issues.append('no measured vanilla searches in window: no path-search cost comparison')
    if zombies and mode in ('performance','combined') and sums['flow_hits'] == 0:
        issues.append('no shared Path substitutions in window: no evidence of active flow routing')
    if zombies and mode in ('tactical','combined') and sums['tactical_accepted'] == 0:
        if schema < 5 or not any(sums[c] for c in TACTICAL_HELD_COUNTERS + (KEPT_COUNTERS[:2] if schema >= 6 else [])):
            issues.append('no accepted tactical Path substitutions in window')
    if zombies and mode in ('tactical','combined') and schema >= 5:
        if not any(sums[c] for c in TACTICAL_INSTALL_COUNTERS + TACTICAL_HELD_COUNTERS + (KEPT_COUNTERS[:2] if schema >= 6 else [])):
            issues.append('no confirmed installation or held tactical path observation in window')
        if schema >= 6 and (sums['crowd_goal_invalid'] or sums['crowd_request_invalid']):
            issues.append('invalid crowd instrumentation events: physical crowd diagnostics incomplete')
    spacings = [nxt['start_offset_ns'] - prev['start_offset_ns'] for prev, nxt in zip(w, w[1:])]
    outside_work = [spacing - prev['work_ns'] for spacing, prev in zip(spacings, w)]
    largest_gap = max(range(len(spacings)), key=spacings.__getitem__)
    timing_warnings = []
    if max(outside_work) > 250_000_000:
        timing_warnings.append('unmeasured inter-tick interval exceeds 250 ms; TPS and tick-work statistics differ, inspect timing before attributing changes')
    result = dict(
        schema=schema,
        measurement='observed_navigation' if extended else 'observed_vanilla_navigation',
        captured_ticks=len(rows), warmup_removed=warmup, first_tick=w[0]['tick'], last_tick=w[-1]['tick'], ticks=n,
        tick_work_ms={'mean': sum(ns)/n/1e6, **{f'p{pct}': ns[ceil(pct*n/100)-1]/1e6 for pct in (50, 95, 99)}, 'max': ns[-1]/1e6},
        ticks_over_50ms=sum(t > 50_000_000 for t in ns),
        tps_interval=(n-1)*1e9/(w[-1]['start_offset_ns']-w[0]['start_offset_ns']),
        largest_start_gap_ms=spacings[largest_gap]/1e6, largest_start_gap_after_tick=w[largest_gap]['tick'],
        largest_outside_work_gap_ms=max(outside_work)/1e6, timing_warnings=timing_warnings,
        totals=sums, cpu_percent=None, rss_bytes=None, unique_pursuers=None, active_zombie_count=None,
        expected_population=zombies, quality_flags=issues, performance_claim=False,
    )
    if extended:
        attempts = sums['flow_hits'] + sums['flow_fallbacks']
        result['mode'] = mode
        result['flow_attempts'] = attempts
        result['flow_hit_fraction'] = sums['flow_hits']/attempts if attempts else None
        result['flow_diagnostics'] = flow_diagnostics(w, sums)
    if schema >= 4:
        tactical = tactical_diagnostics(w,sums)
        result['tactical_diagnostics'] = tactical
        result['tactical_claim'] = False
        if schema >= 5:
            result['tactical_lifecycle'] = tactical_lifecycle(w,sums)
        if schema >= 6:
            result['tactical_lifecycle']['returned_alternatives'] = sums['tactical_accepted']
            result['crowd_diagnostics'] = crowd_diagnostics(w,sums)
        if schema >= 7:
            assessments = {c.removeprefix('tactical_target_'):sums[c] for c in TACTICAL_TARGET_COUNTERS}
            approach_ground = {c.removeprefix('approach_target_'):sums[c] for c in APPROACH_GROUND_COUNTERS}
            n = sum(approach_ground.values())
            result['target_ground_diagnostics'] = dict(
                tactical_assessments=assessments,assessment_events=sum(assessments.values()),
                actual_near_position_samples_by_target_ground_state=approach_ground,
                airborne_near_sample_fraction=approach_ground['airborne']/n if n else None,
                low_airborne_returned=sums['tactical_low_airborne_returned'],
                measured_occupancy_used=sums['tactical_measured_occupancy_used'],
                note='Assessments are observed policy evaluations, not unique targets or a partition of tactical attempts. Ground-state counts are actual near-position callbacks, not elapsed player airborne ticks.',
            )
        if schema==23:
            result['combined_diagnostics']={event:sums[COMBINED_PREFIX+event] for event in COMBINED_NAMES}
            c=result['combined_diagnostics'];c['override_returned']=c['shared_local_returned']+c['shared_retarget_returned']
            c['actual_both_mode_activity']=mode=='combined' and sums['flow_hits']>0 and sums['tactical_accepted']>0 and sum(sums[k] for k in TACTICAL_INSTALL_KIND_COUNTERS)>0
            c['same_request_override_and_installed_observed']=mode=='combined' and c['override_returned']>0 and c['shared_override_installed']>0
            c['note']='Shared supplied means the Performance solver provided an exact private direct Path. It is not necessarily installed. Explicit scoped handoff either retains the exact field Path or returns a validated local/retarget override; not-handed is counted separately and retains the field. Only actual returned shared override tokens installed/held/progressed under this capture epoch contribute to those counters, never inherited by unrelated/native successors. A completed nested native search is the original measured inner solver call with an explicit Performance exclusion, still included in total searches. Do not add nesting route durations or sum flow hits and Tactical accepts as distinct requests.'
            if zombies and mode=='combined' and not c['same_request_override_and_installed_observed']:
                issues.append('no exact same-request shared field to Tactical override installation observed in window')
        if zombies and mode in ('tactical','combined'):
            issues.extend(tactical['behavior_flags'])
    return result


def compare_pair(off_rows, performance_rows, *, expected_ticks, zombies, warmup=0, operator_verified=False, expected_schema=None, expected_variant=None):
    """Report a matched OFF/Performance or OFF/Tactical pair, not a statistical performance verdict.

    The caller must attest fixture parity. We cannot infer active mob identities
    from goal-tick callbacks or bind a CSV to a particular in-game scenario.
    Material comparison fields are withheld for questionable activity.
    """
    if expected_ticks is None or zombies is None:
        raise ValueError('paired comparison requires --expect-ticks and --zombies')
    if capture_schema(off_rows) != capture_schema(performance_rows):
        raise ValueError('paired comparison requires the same capture schema; report different revision summaries separately')
    variant = capture_mode(performance_rows)
    if variant not in ('performance','tactical','combined') or (expected_variant is not None and variant != expected_variant):
        raise ValueError('paired comparison requires Performance, Tactical or Combined positional CSV in the expected mode')
    label = variant.capitalize()
    off_full = summarize(off_rows, 0, expected_ticks, zombies, 'off', expected_schema)
    perf_full = summarize(performance_rows, 0, expected_ticks, zombies, variant, expected_schema)
    windows = {'full': (off_full, perf_full)}
    if warmup:
        if warmup < 2:
            raise ValueError('paired cold start must contain at least two ticks')
        windows['warm'] = (summarize(off_rows, warmup, expected_ticks, zombies, 'off'),
                           summarize(performance_rows, warmup, expected_ticks, zombies, variant))
        windows['cold_start'] = (summarize(off_rows[:warmup], zombies=zombies, expected_mode='off'),
                                 summarize(performance_rows[:warmup], zombies=zombies, expected_mode=variant))
    global_flags = [] if operator_verified else [
        'operator has not attested a matched fixture and valid pursuit in both runs'
    ]
    flags, cautions = list(global_flags), []
    reports = {}
    for name, (off, perf) in windows.items():
        local_flags, local_cautions = [], []
        for mode, item in [('OFF', off), (label, perf)]:
            issues = list(item['quality_flags'])
            if variant in ('tactical','combined') and mode == 'OFF' and zombies:
                issues += item['tactical_diagnostics']['behavior_flags']
            for issue in issues:
                if name == 'cold_start' and mode == label and issue.startswith('no shared Path substitutions'):
                    local_cautions.append('cold start: no shared Path substitutions; measured construction/fallback overhead only')
                elif name == 'cold_start' and variant in ('tactical','combined') and issue.startswith(('no known measured near-player','no known observed Vanilla tryAttack','no accepted tactical Path substitutions','no confirmed installation or held tactical path')):
                    local_cautions.append(f'cold start {mode}: {issue}')
                else:
                    local_flags.append(f'{mode}: {issue}')
            local_flags.extend(f'{mode}: {warning}' for warning in item['timing_warnings'])
        off_goal = off['totals']['eligible_goal_ticks']
        perf_goal = perf['totals']['eligible_goal_ticks']
        if perf_goal < off_goal:
            warning = f'{label} recorded fewer eligible goal ticks ({perf_goal} < {off_goal}); do not attribute any work reduction to acceleration'
            local_cautions.append(warning)
            # Counts are only an activity proxy, not a population measurement.
            # A small stochastic difference is informative; >5% lower activity
            # is too material to produce a descriptive delta in that window.
            if perf_goal*100 < off_goal*95:
                local_flags.append(f'{label} eligible goal ticks >5% below OFF in this window')
        if perf_goal > off_goal and (off_goal == 0 or perf_goal*100 > off_goal*105):
            local_cautions.append(f'{label} recorded materially more eligible goal ticks; conditions may differ')
        if variant in ('tactical','combined'):
            a,b = off['tactical_diagnostics'],perf['tactical_diagnostics']
            if b['attack_attempts']['total'] < a['attack_attempts']['total']:
                local_cautions.append('Tactical recorded fewer actual attack attempts: higher flank share alone may hide slower arrivals')
            if b['first_observed_attacker_target_pairs']['total'] < a['first_observed_attacker_target_pairs']['total']:
                local_cautions.append('Tactical recorded fewer first observed attacker-target pairs in this window; use complete capture and visual arrival checks')
        blocked = bool(global_flags or local_flags)
        reports[name] = dict(off=off, quality_flags=local_flags, cautions=local_cautions,
                             eligible_goal_tick_ratio=perf_goal/off_goal if off_goal else None,
                             observed_deltas=None if blocked else {
                                 f'tick_work_ms_{variant}_minus_off': {key: perf['tick_work_ms'][key] - value for key, value in off['tick_work_ms'].items()},
                                 f'tps_{variant}_minus_off': perf['tps_interval'] - off['tps_interval'],
                                 f'vanilla_searches_{variant}_minus_off': perf['totals']['searches'] - off['totals']['searches'],
                                 f'vanilla_search_ns_{variant}_minus_off': perf['totals']['search_ns'] - off['totals']['search_ns'],
                             })
        reports[name][variant] = perf
        if variant in ('tactical','combined'):
            def delta(a_value,b_value):
                return b_value-a_value if a_value is not None and b_value is not None else None
            reports[name]['observed_behavior_deltas'] = None if blocked else {
                'near_flank_or_rear_fraction_tactical_minus_off': delta(a['near_position_samples']['flank_or_rear_fraction'],b['near_position_samples']['flank_or_rear_fraction']),
                'pre_first_attack_near_flank_or_rear_fraction_tactical_minus_off': delta(a['pre_first_attack_near_position_samples']['flank_or_rear_fraction'],b['pre_first_attack_near_position_samples']['flank_or_rear_fraction']),
                'first_attack_flank_or_rear_fraction_tactical_minus_off': delta(a['first_observed_attacker_target_pairs']['flank_or_rear_fraction'],b['first_observed_attacker_target_pairs']['flank_or_rear_fraction']),
                'attack_attempts_tactical_minus_off': b['attack_attempts']['total']-a['attack_attempts']['total'],
                'first_attack_pairs_tactical_minus_off': b['first_observed_attacker_target_pairs']['total']-a['first_observed_attacker_target_pairs']['total'],
                'first_attack_tick_tactical_minus_off': delta(a['first_attack_attempt_tick'],b['first_attack_attempt_tick']),
                'all_four_sector_target_tick_fraction_tactical_minus_off': delta(a['occupancy']['all_four_sector_fraction'],b['occupancy']['all_four_sector_fraction']),
            }
        flags.extend(f'{name}: {flag}' for flag in local_flags)
        cautions.extend(f'{name}: {warning}' for warning in local_cautions)
    result = dict(schema=off_full['schema'], measurement='observed_matched_pair', expected_population=zombies,
                  expected_ticks=expected_ticks, warmup_ticks=warmup, operator_verified=operator_verified,
                  quality_flags=flags, cautions=cautions, windows=reports, performance_claim=False)
    if off_full['schema'] >= 4:
        result.update(comparison_mode=variant,tactical_claim=False)
    return result


def load(path):
    with path.open(newline='', encoding='utf-8') as f:
        return read_rows(f)


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('csv', type=Path)
    p.add_argument('--warmup', type=int, default=0, help='discard early ticks (single report); split cold/warm windows (pair)')
    p.add_argument('--expect-ticks', type=int, help='reject interrupted/cut-short captures')
    p.add_argument('--zombies', type=int, choices=(0, 1, 16, 32, 64, 128, 256), help='expected fixture size, not actual measured active mobs')
    p.add_argument('--mode', choices=('legacy', 'off', 'performance', 'tactical', 'combined'), help='reject capture from another mode or schema')
    p.add_argument('--expect-schema', type=int, choices=(1, 2, 3, 4, 5, 6, 7, 23), help='require legacy (1), Phase 2 (2), Phase 2.1 (3), Phase 3 (4), Phase 3.1 (5), Phase 3.2 (6) Phase 3.3 (7) or independent Phase 4 (23) capture format')
    p.add_argument('--strict', action='store_true', help='exit 3 if a quality flag is raised')
    p.add_argument('--compare-off', type=Path, help='paired OFF capture of same schema (positional CSV Performance or Tactical); requires expected ticks/population')
    p.add_argument('--operator-verified', action='store_true', help='pair only: owner manually verified same fixture and pursuit, including population/targets; not an automated proof')
    args = p.parse_args()
    try:
        if args.operator_verified and args.compare_off is None:
            raise ValueError('--operator-verified requires --compare-off')
        rows = load(args.csv)
        if args.compare_off is None:
            out = summarize(rows, args.warmup, args.expect_ticks, args.zombies, args.mode, args.expect_schema)
        else:
            if args.mode not in (None, 'performance', 'tactical'):
                raise ValueError('--compare-off only accepts a Performance or Tactical positional CSV')
            out = compare_pair(load(args.compare_off), rows, expected_ticks=args.expect_ticks,
                               zombies=args.zombies, warmup=args.warmup, operator_verified=args.operator_verified, expected_schema=args.expect_schema, expected_variant=args.mode)
    except (OSError, ValueError, csv.Error) as exc:
        p.exit(2, f'Refused: {exc}\n')
    print(json.dumps(out, indent=2, allow_nan=False))
    return 3 if args.strict and out['quality_flags'] else 0


if __name__ == '__main__':
    sys.exit(main())
