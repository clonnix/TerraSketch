
import sys;sys.path.insert(0,'/home/claude');sys.path.insert(0,'.')
from pipe4 import G
g=G();n=int(sys.argv[1]);base=None
for f in sys.argv[2:]:
    g.load(f,n);rows=[]
    for _ in range(3):
        a=g.go(2.0,2.0)[0];b=g.go(0.9)[0];rows.append((a[0]/n*1e6,a[1]/n*1e6,b[2]/n*1e6,b[3]/n*1e6))
    r=[min(x[i] for x in rows) for i in range(4)];s=r[0]+r[1]+0.03*(r[2]+r[3])
    print(f"{f.split('/')[-1]:30s} octaves {g.soc:3d}/{g.oc:3d} compile {g.compile:5.1f} s | per seed us: sieve shuffle {r[0]:7.3f} sift {r[1]:7.3f} | shuffle {r[2]:7.3f} look {r[3]:7.3f} | about {1e6/s:10.0f} seeds/s",flush=True)
