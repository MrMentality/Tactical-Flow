#!/usr/bin/env python3
"""Linux only: sample CPU time and RSS of an explicitly chosen local server PID. No JVM attach."""
import argparse
import csv
import os
from pathlib import Path
import time

def parse_stat(record):
    # /proc/PID/stat: comm can contain spaces/parentheses. Last ')' ends comm.
    fields=record[record.rindex(')')+2:].split()
    return int(fields[19]),int(fields[11])+int(fields[12]),int(fields[21]) # starttime, user+system ticks, RSS pages

def main():
    p=argparse.ArgumentParser(description=__doc__); p.add_argument('--pid',type=int,required=True); p.add_argument('--seconds',type=int,default=120); p.add_argument('--out',type=Path,required=True)
    args=p.parse_args()
    if not (args.pid>0 and 1<=args.seconds<=3600): p.error('requires positive PID and 1..3600 seconds')
    path=Path(f'/proc/{args.pid}/stat')
    try:
        hz=os.sysconf('SC_CLK_TCK'); pagesize=os.sysconf('SC_PAGE_SIZE'); identity,ticks,_=parse_stat(path.read_text()); before=time.monotonic_ns()
        with args.out.open('x',newline='') as f:
            writer=csv.writer(f); writer.writerow(['unix_time_ns','elapsed_interval_s','cpu_percent_one_core_100','rss_bytes']); f.flush()
            for _ in range(args.seconds):
                time.sleep(1); identity2,newticks,pages=parse_stat(path.read_text()); now=time.monotonic_ns()
                if identity2!=identity or newticks<ticks: raise ValueError('PID recycled; partial output retained')
                elapsed=(now-before)/1e9; writer.writerow([time.time_ns(),elapsed,100*(newticks-ticks)/hz/elapsed,pages*pagesize]); f.flush(); ticks,before=newticks,now
    except (OSError,ValueError,IndexError) as exc: p.exit(2,f'Failed: {exc}\n')
if __name__=='__main__': main()
