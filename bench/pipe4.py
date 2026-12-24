import moderngl,numpy as np,sys,time,os
class G:
    def __init__(s): s.c=moderngl.create_standalone_context(backend='egl',require=430);s.warm=0
    def load(s,d,n,cap=None,edit=None):
        d+='/';R=lambda f:open(d+f,'rb').read();c=s.c;s.n=n;s.cap=cap or n;e=edit or (lambda name,t:t);rnd='//%d\n'%time.time_ns()
        T=lambda f:e(f,R(f).decode())+rnd;t=time.time()
        s.P={k:c.compute_shader(T(f)) for k,f in dict(sh='shuffle.glsl',lk='look.glsl',ssh='sieve-shuffle.glsl',sv='sieve.glsl',fn='fine.glsl').items() if os.path.exists(d+f)};s.compile=time.time()-t
        s.oc,ox,oz,cols,step,s.words=map(int,R('layout.txt').split());s.soc,s.swords,*sl=map(int,R('sieve-layout.txt').split());fl=list(map(int,R('fine-layout.txt').split()))
        s.all=R('seeds.bin');pr=R('probes.bin');sp=R('sieve-probes.bin');fp=R('fine-probes.bin')
        for x in getattr(s,'B',{}).values():x.release()
        s.B={0:c.buffer(reserve=n*24+16),'t':c.buffer(reserve=s.cap*s.words*4),2:c.buffer(pr),3:c.buffer(reserve=16+16*n),5:c.buffer(reserve=32+4096+4*n),'sp':c.buffer(sp),'fp':c.buffer(fp),7:c.buffer(reserve=16+65536+36*n),'g':c.buffer(reserve=n*s.swords*4)}
        s.U={k:c.buffer(R(k+'.bin')) for k in ('names','numbers','sieve-names','sieve-numbers')}
        def st(p,**k):
            for a,v in k.items():
                if a in p:p[a]=v
        s.st=st;P=s.P
        for x in P.values():st(x,count=n)
        st(P['lk'],probe_count=len(pr)//48,step_size=step,lenient=False,most_results=n,origin=(ox,oz),columns=cols)
        for k,l,q in (('sv',sl,sp),('fn',fl,fp)):st(P[k],probe_count=len(q)//32,size=(l[0],l[1]),origin=(l[2],l[3]),step_size=l[4],most=s.cap)
        s.q=[c.query(time=True) for _ in range(5)];s.batch(0)
        for _ in range(1 if s.warm else 60 if os.path.exists('/content') else 1):s.go(2.0,0.5,0.5)
        s.warm=1;return s
    def batch(s,b):
        T=len(s.all)//24;s.B[0].write(s.all[b*s.n*16:(b+1)*s.n*16]+s.all[T*16+b*s.n*8:T*16+(b+1)*s.n*8])
    def go(s,needed,sieve=None,fine=None,margin=0.1,lenient=False,learns=False):
        """Everything for one batch: the seconds of shuffling, the sieve, shuffling, the fine sieve and the look, and how many are found, left after the sieve, and left after the fine one."""
        c=s.c;B=s.B;P=s.P;on=sieve is not None;q=s.q
        for i in (0,2,3,5,7):B[i].bind_to_storage_buffer(i)
        B[3].write(bytes(16));B[7].write(np.array([0,0,1,1]+[0]*16384,np.uint32).tobytes());B[5].write(np.array([0,s.oc,0,1,0,1,1,0]+[0]*1024,np.uint32).tobytes());m=s.cap if on else 0
        for k in ('sh','lk','fn'):s.st(P[k],most_chosen=m)
        s.st(P['lk'],needed=needed,lenient=lenient,most_close=0 if fine is None else s.cap)
        if on:
            s.st(P['sv'],needed=int(max(0,sieve)*65535));B['g'].bind_to_storage_buffer(1);B['sp'].bind_to_storage_buffer(6);s.U['sieve-names'].bind_to_uniform_block(0)
            with q[0]:P['ssh'].run(s.soc,(s.n+63)//64)
            c.memory_barrier();s.U['sieve-numbers'].bind_to_uniform_block(0);s.U['sieve-numbers'].bind_to_storage_buffer(4)
            with q[1]:P['sv'].run(s.n)
            c.memory_barrier()
        B['t'].bind_to_storage_buffer(1);s.U['names'].bind_to_uniform_block(0)
        with q[2]:
            if on:P['sh'].run_indirect(B[5],4)
            else:P['sh'].run(s.oc,(s.n+63)//64)
        c.memory_barrier();s.U['numbers'].bind_to_uniform_block(0);s.U['numbers'].bind_to_storage_buffer(4)
        if fine is not None:
            s.st(P['fn'],needed=int(max(0,fine)*65535),margin=margin,learns=learns);B['fp'].bind_to_storage_buffer(6)
            with q[3]:
                if on:P['fn'].run_indirect(B[5],16)
                else:P['fn'].run(s.n)
            c.memory_barrier()
        with q[4]:
            if fine is not None:P['lk'].run_indirect(B[7],4)
            elif on:P['lk'].run_indirect(B[5],16)
            else:P['lk'].run(s.n)
        c.memory_barrier();T=[q[i].elapsed/1e9 if (i in (2,4) or (on and i<2) or (fine is not None and i==3)) else 0 for i in range(5)]
        r=np.frombuffer(B[3].read(),np.uint32);s.res=r[4:4+4*min(r[0],s.n)].reshape(-1,4)
        return T,int(r[0]),int(np.frombuffer(B[5].read(4),np.uint32)[0]) if on else s.n,int(np.frombuffer(B[7].read(4),np.uint32)[0]) if fine is not None else 0
    def level(s,what,share,**k):
        """the score that lets this share of all seeds through"""
        lo,hi=0.0,1.0
        for _ in range(11):
            m=(lo+hi)/2;a=dict(needed=2.0);a.update(k);a[what]=m;T,f,v,l=s.go(**a);x={'needed':f,'sieve':v,'fine':l}[what]/s.n
            if x>share:lo=m
            else:hi=m
        return hi
