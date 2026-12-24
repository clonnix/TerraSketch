import moderngl,numpy as np,sys,time,os
class G:
    """rough shuffle, rough sieve, fine shuffle, fine sieve, shuffle, look"""
    def __init__(s): s.c=moderngl.create_standalone_context(backend='egl',require=430);s.warm=0
    def load(s,d,n,cap=None,edit=None):
        d+='/';R=lambda f:open(d+f,'rb').read();c=s.c;s.n=n;s.cap=cap or n;rnd='//%d\n'%time.time_ns()
        T=lambda f:(edit or (lambda name,t:t))(f,R(f).decode())+rnd;t=time.time()
        s.P={k:c.compute_shader(T(f)) for k,f in dict(sh='shuffle.glsl',lk='look.glsl',ssh='sieve-shuffle.glsl',sv='sieve.glsl',fsh='fine-shuffle.glsl',fn='fine.glsl',esh='exact-shuffle.glsl',ex='exact.glsl').items() if os.path.exists(d+f)};s.exact='ex' in s.P;s.compile=time.time()-t
        s.oc,ox,oz,cols,step,s.words=map(int,R('layout.txt').split());s.soc,s.swords,*sl=map(int,R('sieve-layout.txt').split());s.foc,s.fwords,*fl=map(int,R('fine-layout.txt').split())
        s.eoc,s.ewords,*el=map(int,R('exact-layout.txt').split()) if s.exact else (0,1,0,0,0,0,0,0);s.all=R('seeds.bin');pr=R('probes.bin');s.sl=sl;s.fl=fl
        for x in getattr(s,'B',{}).values():x.release()
        s.B={0:c.buffer(reserve=n*24+16),'t':c.buffer(reserve=s.cap*s.words*4),2:c.buffer(pr),3:c.buffer(reserve=16+16*n),5:c.buffer(reserve=32+4096+4*n),7:c.buffer(reserve=32+65536+36*n),'g':c.buffer(reserve=n*s.swords*4),'f':c.buffer(reserve=s.cap*s.fwords*4),8:c.buffer(reserve=32+65536+36*n),'e':c.buffer(reserve=s.cap*s.ewords*4)}
        s.U={k:c.buffer(R(k+'.bin')) for k in ('names','numbers','sieve-names','sieve-numbers','fine-names','fine-numbers')+(('exact-names','exact-numbers') if s.exact else ())}
        s.X={k:s.pictures(d+k) for k in ('sieve','fine')+(('exact',) if s.exact else ())}
        def st(p,**k):
            for a,v in k.items():
                if a in p:p[a]=v
        s.st=st;P=s.P
        for x in P.values():st(x,count=n)
        st(P['lk'],probe_count=len(pr)//48,step_size=step,lenient=False,most_results=n,origin=(ox,oz),columns=cols)
        for k,l in (('sv',sl),('ssh',sl),('fn',fl),('fsh',fl))+((('ex',el),('esh',el)) if s.exact else ()):st(P[k],origin=(l[2],l[3]),most=s.cap)
        s.q=[c.query(time=True) for _ in range(8)];s.batch(0)
        for _ in range(1 if s.warm else 60 if os.path.exists('/content') else 1):s.go(2.0,0.5,0.5)
        s.warm=1;return s
    def pictures(s,name):
        if not os.path.exists(name+'-tables.txt'):return []
        a=np.fromfile(name+'-tables.bin',np.float32).astype(np.float16);at=0;r=[];c=s.c
        for l in open(name+'-tables.txt'):
            k,*z=l.split();z=tuple(map(int,z));m=z[0]*z[1]*z[2]*4;x=a[at:at+m].tobytes();at+=m
            t=c.texture(z[:2],4,x,dtype='f2') if k=='Lines' else c.texture_array(z,4,x,dtype='f2') if k=='Layers' else c.texture3d(z,4,x,dtype='f2')
            t.filter=(moderngl.LINEAR,moderngl.LINEAR);t.repeat_x=False;t.repeat_y=False
            if k=='Solid':t.repeat_z=False
            r.append(t)
        return r
    def show(s,k):
        for i,t in enumerate(s.X[k]):t.use(i)
    def batch(s,b):
        T=len(s.all)//24;s.B[0].write(s.all[b*s.n*16:(b+1)*s.n*16]+s.all[T*16+b*s.n*8:T*16+(b+1)*s.n*8])
    def go(s,needed,sieve=None,fine=None,margin=0.07,lenient=False,learns=False,exact=None):
        """The seconds of all six steps, and how many are found, left after the rough sieve, and left after the fine one."""
        c=s.c;B=s.B;P=s.P;on=sieve is not None;q=s.q;U=s.U
        for i in (0,2,3,5,7):B[i].bind_to_storage_buffer(i)
        B[3].write(bytes(16));B[7].write(np.array([0,0,1,1,s.eoc if s.exact and exact is not None else s.oc,0,1,0]+[0]*16384,np.uint32).tobytes());B[5].write(np.array([0,s.foc,0,1,0,1,1,0]+[0]*1024,np.uint32).tobytes());m=s.cap if on else 0
        for k in ('sh','lk','fsh','fn')+(('esh','ex') if s.exact else ()):s.st(P[k],most_chosen=m,most_close=s.cap if on else 0)
        s.st(P['lk'],needed=needed,lenient=lenient);T=[0]*6
        def run(i,k,x=0,y=1,at=None,buffer=None):
            with q[i]:
                if buffer is not None:P[k].run_indirect(B[buffer],at)
                else:P[k].run(x,y)
            c.memory_barrier()
        if on:
            s.st(P['sv'],needed=int(max(0,sieve)*65535));s.st(P['fn'],needed=int(max(0,fine)*65535),margin=margin,learns=learns)
            B['g'].bind_to_storage_buffer(1);U['sieve-names'].bind_to_uniform_block(0);run(0,'ssh',s.soc,(s.n+31)//32)
            U['sieve-numbers'].bind_to_uniform_block(0);s.show('sieve');run(1,'sv',s.n)
            B['f'].bind_to_storage_buffer(1);U['fine-names'].bind_to_uniform_block(0);run(2,'fsh',at=4,buffer=5)
            U['fine-numbers'].bind_to_uniform_block(0);s.show('fine');run(3,'fn',at=16,buffer=5)
            if s.exact and exact is not None:
                B[8].write(np.array([0,0,1,1,s.oc,0,1,0]+[0]*4,np.uint32).tobytes());B[8].bind_to_storage_buffer(8);s.st(P['ex'],needed=int(max(0,exact)*65535))
                B['e'].bind_to_storage_buffer(1);U['exact-names'].bind_to_uniform_block(0);run(6,'esh',at=16,buffer=7)
                U['exact-numbers'].bind_to_uniform_block(0);s.show('exact');run(7,'ex',at=4,buffer=7);B[8].bind_to_storage_buffer(7)
        last=8 if on and s.exact and exact is not None else 7
        B['t'].bind_to_storage_buffer(1);U['names'].bind_to_uniform_block(0)
        run(4,'sh',at=16,buffer=last) if on else run(4,'sh',s.oc,(s.n+31)//32)
        U['numbers'].bind_to_uniform_block(0)
        run(5,'lk',at=4,buffer=last) if on else run(5,'lk',s.n)
        T=[q[i].elapsed/1e9 if (on or i>3) and (i<6 or last==8) else 0 for i in range(8)]
        r=np.frombuffer(B[3].read(),np.uint32);s.res=r[4:4+4*min(r[0],s.n)].reshape(-1,4)
        return T,int(r[0]),int(np.frombuffer(B[5].read(4),np.uint32)[0]) if on else s.n,int(np.frombuffer(B[7].read(4),np.uint32)[0]) if on else 0
