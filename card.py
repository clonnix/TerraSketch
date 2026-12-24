# card.py [mods]: measures all steps on a real card. Expects the formulas in f/, the drawings in lay/ and the program that writes everything
import sys,os,subprocess,time,numpy as np
here=os.path.dirname(os.path.abspath(__file__));sys.path.insert(0,here);import pipe5
NAMES=dict(van='drawing',jj='drawing-jjthunder',terra='drawing-terralith',tect='drawing-tectonic',lith='drawing-lithosphere',still='drawing-still-life',jj26='26.2_jjthunder',bop='drawing-biomes-o-plenty',pack='mod-pack')
SHARES=dict(van=(.138,.294),jj=(.095,.66),jj26=(.095,.66),terra=(.15,.3),tect=(.225,.58),lith=(.367,.224),still=(.367,.224),bop=(.138,.294),pack=(.15,.3))
def write(m,s,seeds,root='/tmp/card'):
    d='%s/%s-%s'%(root,m,s);os.makedirs(d,exist_ok=True)
    subprocess.run([os.environ['WRITE'],here+'/f/%s.json'%NAMES[m],d,'write'],env=dict(os.environ,SEEDS=str(seeds),DRAWING=here+'/lay/s%s.txt'%s),check=True,stdout=subprocess.DEVNULL);return d
def level(g,what,share,**k):
    lo,hi=0.0,1.0
    for _ in range(11):
        m=(lo+hi)/2;a=dict(needed=2.0);a.update(k);a[what]=m;T,f,v,l=g.go(**a);x={'sieve':v,'fine':l}[what]/g.n
        if x>share:lo=m
        else:hi=m
    return hi
def measure(m,s='4',n=32768,edit=None,g=None,shares=None,batches=6):
    d=write(m,s,n*2);g=g or pipe5.G();a,b=shares or SHARES[m]
    w=int(open(d+'/sieve-layout.txt').read().split()[1])*4;n=min(n,int(400e6/w)//2048*2048);fw=int(open(d+'/exact-layout.txt').read().split()[1])*4 if os.path.exists(d+'/exact-layout.txt') else 1
    g.load(d,n,cap=int(n*min(1,a*1.3)),edit=edit);
    A=level(g,'sieve',a,fine=2.0);F=level(g,'fine',a*b,sieve=A);X=0.9
    r=[]
    for i in range(30+batches*3):T,f,v,l=g.go(0.94,A,F,exact=X);r.append(T)
    T=np.median(np.array(r[30:]),0)*1e9;one=T/n
    print('%-6s s%s %6d seeds: shuffle %.1f sieve %.1f | per chosen %.0f + %.0f | per left %.0f + %.0f | look %.1f + %.1f per seed || %.1f ns = %.2f M/s, compiled in %.1f s'%(m,s,n,one[0],one[1],T[2]/max(v,1),T[3]/max(v,1),T[6]/max(l,1),T[7]/max(l,1),one[4],one[5],T.sum()/n,1e3*n/T.sum(),g.compile),flush=True);return g,T,(v,l,f)
if __name__=='__main__':
    g=None
    for x in sys.argv[1:] or ['van','jj','tect','terra','lith','jj26']:g,_,_=measure(x.split('-')[0],(x.split('-')+['4'])[1],g=g)
