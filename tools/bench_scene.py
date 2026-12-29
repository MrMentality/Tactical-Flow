#!/usr/bin/env python3
"""Generate a reproducible 1.20.1 datapack for a disposable overworld only. No I/O to saves."""
import argparse
import json
from pathlib import Path
import random
from zipfile import ZipFile, ZipInfo, ZIP_DEFLATED

POPULATIONS = (0, 1, 16, 32, 64, 128, 256)
TERRAINS = ('flat', 'chicane', 'overpass', 'block-maze')
Y = 180   # floor in an empty sky layer of a disposable default Superflat world
R = 24
NS = 'tfbench'


def scene(terrain='flat', zombies=16, players=1, seed=2312, motion='still', ticks=600, capture=False, warm_probe=0):
    if terrain not in TERRAINS or zombies not in POPULATIONS or players not in (1, 2):
        raise ValueError('unsupported terrain, population or participants')
    if motion not in ('still', 'steps') or not (20 <= ticks <= 12000) or ticks % 20:
        raise ValueError('motion must be still/steps; ticks must be 20..12000 in multiples of 20')
    if warm_probe and (terrain != 'flat' or zombies < 16 or players != 1 or motion != 'still'
                       or not capture or not (20 <= warm_probe <= 60) or ticks < warm_probe + 20):
        raise ValueError('warm probe requires flat/still, one player, >=16 zombies, capture, delay 20..60 ticks, and >=20 fresh-wave ticks')
    centers = [i * 96 for i in range(players)]
    height = Y + (5 if terrain == 'overpass' else 1)
    files = {'pack.mcmeta': json.dumps({'pack': {'pack_format': 15, 'description': 'Tactical Flow: disposable benchmark world only'}}),
             'tfbench-scenario.json': json.dumps(dict(format=1, minecraft='1.20.1',terrain=terrain,zombies=zombies,players=players,layout_seed=seed,motion=motion,capture_ticks=ticks,capture_via_mod=capture,centers=centers), sort_keys=True, indent=2)}
    if warm_probe:
        metadata = json.loads(files['tfbench-scenario.json'])
        metadata.update(warm_probe_delay=warm_probe, warm_probe_initial=2)
        files['tfbench-scenario.json'] = json.dumps(metadata, sort_keys=True, indent=2)
    def add(name, lines): files[f'data/{NS}/functions/{name}.mcfunction'] = '\n'.join(lines)+'\n'
    def msg(t): return 'tellraw @a '+json.dumps('[TF bench] '+t)
    def playersel(i): return f'@a[tag=tfbench_p{i+1}]'
    # All chunks used by fills/spawns are already loaded via players. Never force-load.
    chunks = [(cx,cz) for c in centers for cx in range((c-R)//16, (c+R)//16+1) for cz in range((-R)//16,R//16+1)]
    loaded = ' '.join(f'if loaded {x*16} {Y} {z*16}' for x,z in chunks)
    add('setup',[msg('Setup requires every arena loaded; wait for SETUP OK.'),
                 f'execute in minecraft:overworld {loaded} run function {NS}:internal/setup'])
    setup = ['scoreboard objectives add tfbench dummy','scoreboard players set #ready tfbench 0',
             'scoreboard players set #running tfbench 0','difficulty normal','time set midnight',
             'gamerule doDaylightCycle false','gamerule doWeatherCycle false','weather clear',
             'gamerule doMobSpawning false','gamerule maxEntityCramming 0','gamerule doMobLoot false',
             'gamerule mobGriefing false']
    for c in centers:
        setup += [f'fill {c-R} {Y} {-R} {c+R} {Y} {R} minecraft:smooth_stone',
                  f'fill {c-R} {Y+1} {-R} {c+R} {Y+9} {R} minecraft:air']
        # Perimeter prevents mobs from wandering/falling off this raised test arena.
        for (x1,z1,x2,z2) in ((-R,-R,R,-R),(-R,R,R,R),(-R,-R,-R,R),(R,-R,R,R)):
            setup += [f'fill {c+x1} {Y+1} {z1} {c+x2} {Y+1} {z2} minecraft:oak_fence']
        if terrain=='chicane':
            setup += [f'fill {c-17} {Y+1} -5 {c+2} {Y+1} -5 minecraft:oak_fence',
                      f'fill {c-2} {Y+1} 0 {c+17} {Y+1} 0 minecraft:oak_fence']
        if terrain=='block-maze':
            # Supplemental dry, full-cube obstacle case. Keep a direct central
            # corridor plus open detours around both offset walls. All existing
            # scene layouts and spawn coordinates remain byte-identical.
            setup += [f'fill {c-11} {Y+1} -5 {c-3} {Y+3} -5 minecraft:smooth_stone',
                      f'fill {c+2} {Y+1} 0 {c+11} {Y+3} 0 minecraft:smooth_stone']
        if terrain=='overpass':
            setup += [f'fill {c-12} {Y+4} 3 {c+12} {Y+4} 15 minecraft:smooth_stone']
            for k in range(1,5): setup += [f'fill {c-3} {Y+1} {k-2} {c+3} {Y+k} {k-2} minecraft:smooth_stone']
    setup += ['scoreboard players set #setup tfbench 1',msg('SETUP OK. Tag each participant, use spawn, then begin.')]
    add('internal/setup',setup)
    members = [f'execute store result score #p{i+1} tfbench run execute if entity {playersel(i)}' for i in range(players)]
    guarded = ' '.join(f'if score #p{i+1} tfbench matches 1' for i in range(players))
    if players==2: guarded += ' unless entity @a[tag=tfbench_p1,tag=tfbench_p2]'
    guarded += ' '+ ' '.join(f'positioned {c} {height} 7 if entity @a[tag=tfbench_p{i+1},distance=..64]' for i,c in enumerate(centers))
    add('spawn',[msg('Requires one unique tagged participant near each center and no remaining tagged zombies; wait for SPAWN OK.'),*members,
                 f'execute in minecraft:overworld {loaded} if score #setup tfbench matches 1 if score #ready tfbench matches 0 if score #running tfbench matches 0 unless entity @e[type=minecraft:zombie,tag=tfbench_z] {guarded} run function {NS}:internal/spawn'])
    spawn=[]
    for i,c in enumerate(centers):
        sel=playersel(i)
        spawn += [f'gamemode survival {sel}',f'effect give {sel} minecraft:resistance {600+ticks} 4 true',
                  f'tp {sel} {c+0.5} {height} 7.5 180 0']
        # 256 unique, not intersecting starts in a single sector of each arena.
        spots=[(x,z) for z in range(-20,-6) for x in range(-10,10)]
        random.Random(seed+i).shuffle(spots)
        local_n=zombies//players + int(i < zombies%players)
        selected = spots[:local_n]
        # Only the optional diagnostic probe stages the existing stationary wave:
        # farthest two start pursuing first, the rest acquire fresh paths later.
        warm_spots = set(sorted(selected, key=lambda spot: (spot[0]**2+(spot[1]-7)**2, spot), reverse=True)[:2]) if warm_probe else set()
        for x,z in selected:
            suffix = (',"tfbench_warm"' if (x,z) in warm_spots else ',"tfbench_fresh"') if warm_probe else ''
            spawn += [f'summon minecraft:zombie {c+x+0.5} {Y+1} {z+0.5} {{Tags:["tfbench_z"{suffix}],IsBaby:0b,NoAI:1b,PersistenceRequired:1b,CanPickUpLoot:0b,CanBreakDoors:0b}}']
    spawn += ['scoreboard players set #ready tfbench 1',msg('SPAWN OK. Zombies are stationary until begin.')]
    add('internal/spawn',spawn)
    alive = 'execute store result score #alive tfbench run execute if entity @e[type=minecraft:zombie,tag=tfbench_z]'
    add('begin',[msg('Waiting for exact population and participants; wait for BEGIN OK.'),*members,'execute in minecraft:overworld run '+alive,
                 f'execute in minecraft:overworld {loaded} if score #ready tfbench matches 1 if score #running tfbench matches 0 if score #alive tfbench matches {zombies} {guarded} run function {NS}:internal/begin'])
    if capture:
        add('internal/begin',[f'execute store result score #cap tfbench run tacticalflow capture {ticks}',
                              f'execute if score #cap tfbench matches 1.. run function {NS}:internal/queue',
                              'execute unless score #cap tfbench matches 1.. run '+msg('No capture started. Check tacticalflow status before retrying.')])
    else:
        add('internal/begin',[f'function {NS}:internal/queue'])
    add('internal/queue',['scoreboard players set #ready tfbench 0','scoreboard players set #running tfbench 1',f'schedule function {NS}:internal/release 1t replace'])
    begin = ['scoreboard players set #ready tfbench 0','scoreboard players set #running tfbench 1',
             'execute as @e[type=minecraft:zombie,tag=tfbench_z] run data merge entity @s {NoAI:0b}',
             msg('BEGIN OK: tagged zombies released.')]
    if warm_probe:
        begin[2] = 'execute as @e[type=minecraft:zombie,tag=tfbench_z,tag=tfbench_warm] run data merge entity @s {NoAI:0b}'
        begin[3] = msg('BEGIN OK: two distant warmup zombies released. Stay in the same block.')
        begin += [f'schedule function {NS}:internal/release_fresh {warm_probe}t replace']
        fresh_guard = f'execute in minecraft:overworld positioned 0.5 {height} 7.5 if score #running tfbench matches 1'
        add('internal/release_fresh',[
            fresh_guard+f' if entity @a[tag=tfbench_p1,gamemode=survival,distance=..0.49] run function {NS}:internal/fresh',
            fresh_guard+' unless entity @a[tag=tfbench_p1,gamemode=survival,distance=..0.49] run '+msg('PROBE INVALID: target left the original block center; fresh wave not released.')])
        add('internal/fresh',[
            'execute as @e[type=minecraft:zombie,tag=tfbench_z,tag=tfbench_fresh] run data merge entity @s {NoAI:0b}',
            msg(f'FRESH WAVE: {zombies-2} new path seekers released (warm probe).')])
    if motion=='steps': begin += [f'schedule function {NS}:internal/step_0 40t replace']
    begin += [f'schedule function {NS}:internal/end {ticks}t replace']
    add('internal/release',begin)
    # Deliberately discrete target jumps, not an imitation of smooth player motion.
    if motion=='steps':
        for k,(dx,z,yaw) in enumerate(((5,7,90),(5,12,0),(-5,12,-90),(-5,7,180))):
            cmds=[]
            for i,c in enumerate(centers):
                cmds += [f'execute in minecraft:overworld positioned {c} {height} 8 if score #running tfbench matches 1 as @a[tag=tfbench_p{i+1},gamemode=survival,distance=..32] run tp @s {c+dx+0.5} {height} {z+0.5} {yaw} 0']
            cmds += [f'execute if score #running tfbench matches 1 run schedule function {NS}:internal/step_{(k+1)%4} 40t replace']
            add(f'internal/step_{k}',cmds)
    status_msg=['[TF bench] alive=',{'score':{'name':'#alive','objective':'tfbench'}},f' (expected {zombies}); running=',{'score':{'name':'#running','objective':'tfbench'}}]
    for i in range(players): status_msg += [f'; player{i+1}=',{'score':{'name':f'#p{i+1}','objective':'tfbench'}}]
    add('status',['execute in minecraft:overworld run '+alive,*members,'tellraw @a '+json.dumps(status_msg)])
    add('internal/end',['scoreboard players set #running tfbench 0',f'function {NS}:status',msg(f'END: expected {zombies} tagged zombies. Compare alive and participants before accepting results.')])
    add('clear',['scoreboard players set #ready tfbench 0','scoreboard players set #running tfbench 0',f'schedule clear {NS}:internal/release',f'schedule clear {NS}:internal/end',
                 *([f'schedule clear {NS}:internal/step_{k}' for k in range(4)] if motion=='steps' else []),
                 *([f'schedule clear {NS}:internal/release_fresh'] if warm_probe else []),
                 'execute in minecraft:overworld run kill @e[type=minecraft:zombie,tag=tfbench_z]',msg('CLEARED tagged benchmark zombies; terrain/gamerules/player state not restored. Discard disposable world.')])
    return files


def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('--terrain',choices=TERRAINS,default='flat'); p.add_argument('--zombies',type=int,choices=POPULATIONS,default=16)
    p.add_argument('--players',type=int,choices=(1,2),default=1); p.add_argument('--seed',type=int,default=2312)
    p.add_argument('--motion',choices=('still','steps'),default='still'); p.add_argument('--ticks',type=int,default=600)
    p.add_argument('--out',type=Path,required=True,help='new .zip file outside saves; refuses overwrite')
    p.add_argument('--capture',action='store_true',help='include Tactical Flow capture command (requires the mod); baseline observer')
    p.add_argument('--warm-probe',type=int,default=0,metavar='DELAY_TICKS',help='optional Phase 2 smoke: two distant zombies then fresh seekers after measured 20..60 tick delay; flat/still/one player/capture only')
    args=p.parse_args()
    try:
        files=scene(args.terrain,args.zombies,args.players,args.seed,args.motion,args.ticks,args.capture,args.warm_probe)
        with ZipFile(args.out,'x') as out:
            for name,data in sorted(files.items()):
                info=ZipInfo(name,(2020,1,1,0,0,0)); info.compress_type=ZIP_DEFLATED; info.external_attr=0o100644<<16
                out.writestr(info,data+'\n')
    except (ValueError,OSError) as exc: p.exit(2,f'Failed: {exc}\n')
    print(args.out)

if __name__=='__main__': main()
