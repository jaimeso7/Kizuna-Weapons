"""Grades exported move frames for snaps: for every bone, the real turn (as a rotation, not the angle
numbers) from one frame to the next. Anything far past what a body can do in a frame is a snap.
Run from the repo root:  python3 kata-core/frames/check.py kata-core/frames
Uses the newest export of each move."""
import json,glob,math,sys,os
def R(p,y,r):
    p,y,r=map(math.radians,(p,y,r))
    cx,sx,cy,sy,cz,sz=math.cos(p),math.sin(p),math.cos(y),math.sin(y),math.cos(r),math.sin(r)
    Rx=[[1,0,0],[0,cx,-sx],[0,sx,cx]];Ry=[[cy,0,sy],[0,1,0],[-sy,0,cy]];Rz=[[cz,-sz,0],[sz,cz,0],[0,0,1]]
    return mm(Rz,mm(Ry,Rx))
def mm(a,b): return [[sum(a[i][k]*b[k][j] for k in range(3)) for j in range(3)] for i in range(3)]
def ang(a,b):
    t=sum(a[k][i]*b[k][i] for i in range(3) for k in range(3)); c=(t-1)/2; return math.degrees(math.acos(max(-1,min(1,c))))
latest={}
for f in sorted(glob.glob(sys.argv[1]+'/*.json')):
    k=os.path.basename(f).rsplit('_',1)[0]; latest[k]=f
rows=[]
for k,f in sorted(latest.items()):
    d=json.load(open(f)); fr=d['frames']
    worst=[]
    for b in ['right_leg','left_leg','right_shin','left_shin','right_arm','left_arm','root','chest']:
        for i in range(1,len(fr)):
            a=R(*fr[i-1]['bones'][b]); c=R(*fr[i]['bones'][b]); dt=fr[i]['time']-fr[i-1]['time']
            # also euler jump size
            e=max(abs(((fr[i]['bones'][b][j]-fr[i-1]['bones'][b][j]+180)%360)-180) for j in range(3))
            worst.append((ang(a,c),e,b,i+1))
    worst.sort(reverse=True)
    rows.append((worst[0][0],k,worst[:3]))
rows.sort(reverse=True)
for w,k,ws in rows:
    print(f"{k:34s} "+"  ".join(f"{b}@f{i}:{a:.0f}°(euler {e:.0f})" for a,e,b,i in ws))
