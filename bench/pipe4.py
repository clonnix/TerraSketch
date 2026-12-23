import moderngl,numpy as np,sys,time,os
class G:
    def __init__(s): s.c=moderngl.create_standalone_context(backend='egl',require=430);s.warm=0
    def load(s,d,n,cap=None,edit=None):
        d+='/';R=lambda f:open(d+f,'rb').read();c=s.c;s.n=n;s.cap=cap or n;e=edit or (lambda name,t:t);rnd='//%d\n'%time.time_ns()
        T=lambda f:e(f,R(f).decode())+rnd
        t=time.time();s.sh,s.lk,s.ssh,s.sv=[c.compute_shader(T(f)) for f in ('shuffle.glsl','look.glsl','sieve-shuffle.glsl','sieve.glsl')];s.compile=time.time()-t
        s.oc,ox,oz,cols,step,tb=map(int,R('layout.txt').split());s.soc,stb,lc,lr,lx,lz,ls=map(int,R('sieve-layout.txt').split())
        s.all=R('seeds.bin');pr=R('probes.bin');sp=R('sieve-probes.bin');old=getattr(s,'B',{})
        for x in old.values():x.release()
        s.B={0:c.buffer(reserve=n*24+16),1:c.buffer(reserve=s.cap*s.oc*tb*4),2:c.buffer(pr),3:c.buffer(reserve=16+16*n),5:c.buffer(reserve=32+4096+12*n),6:c.buffer(sp),'g':c.buffer(reserve=n*s.soc*stb*4)}
        s.U={k:c.buffer(R(k+'.bin')) for k in ('names','numbers','sieve-names','sieve-numbers')}
        def st(p,**k):
            for a,v in k.items():
                if a in p:p[a]=v
        s.st=st;st(s.sh,count=n);st(s.ssh,count=n)
        st(s.lk,coarse_needed=-1.0,count=n,probe_count=len(pr)//48,step_size=step,needed=0.9,lenient=False,most_results=n,origin=(ox,oz),columns=cols)
        st(s.sv,count=n,probe_count=len(sp)//32,size=(lc,lr),origin=(lx,lz),step_size=ls,most=s.cap,octaves=s.oc)
        s.q=[c.query(time=True) for _ in range(4)];s.batch(0)
        for _ in range(1 if s.warm else 60 if os.path.exists('/content') else 1):s.go(2.0,0.5,-1.0)
        s.warm=1;return s
    def batch(s,b):
        T=len(s.all)//24;s.B[0].write(s.all[b*s.n*16:(b+1)*s.n*16]+s.all[T*16+b*s.n*8:T*16+(b+1)*s.n*8])
    def go(s,needed,sieve=None,coarse=-1.0,margin=2.0):
        """Everything for one batch. Returns the seconds of each step, found, passed the coarse look, passed the sieve."""
        c=s.c;B=s.B
        for i in (0,1,2,3,5,6):B[i].bind_to_storage_buffer(i)
        B[3].write(bytes(16));B[5].write(np.array([0,0,1,1,0,1,1,0]+[0]*1024,np.uint32).tobytes());T=[0,0,0,0]
        s.st(s.sh,most_chosen=0 if sieve is None else s.cap);s.st(s.lk,most_chosen=0 if sieve is None else s.cap,needed=needed,coarse_needed=coarse)
        if sieve is not None:
            s.st(s.sv,needed=int(max(0,sieve)*65535),margin=margin);B['g'].bind_to_storage_buffer(1);s.U['sieve-names'].bind_to_uniform_block(0)
            with s.q[0]:s.ssh.run((s.n*s.soc+63)//64)
            c.memory_barrier();s.U['sieve-numbers'].bind_to_uniform_block(0)
            with s.q[1]:s.sv.run(s.n)
            c.memory_barrier();B[1].bind_to_storage_buffer(1)
        s.U['names'].bind_to_uniform_block(0)
        with s.q[2]:
            if sieve is None:s.sh.run((s.n*s.oc+63)//64)
            else:s.sh.run_indirect(B[5],4)
        c.memory_barrier();s.U['numbers'].bind_to_uniform_block(0)
        with s.q[3]:
            if sieve is None:s.lk.run(s.n)
            else:s.lk.run_indirect(B[5],16)
        c.memory_barrier();T=[s.q[i].elapsed/1e9 if (sieve is not None or i>1) else 0 for i in range(4)]
        r=np.frombuffer(B[3].read(),np.uint32);s.res=r[4:4+4*min(r[0],s.n)].reshape(-1,4);s.head=np.frombuffer(B[5].read(4128),np.uint32);return T,int(r[0]),int(r[1]),int(s.head[0])
    def level(s,what,share,**k):
        lo,hi=0.0,1.0
        for _ in range(11):
            m=(lo+hi)/2;a=dict(needed=2.0);a.update(k);a[what]=m;T,f,p,v=s.go(**a);x={'needed':f,'coarse':p,'sieve':v}[what]/s.n
            if x>share:lo=m
            else:hi=m
        return hi
