import numpy as np,glob
def make(n):
    np.seterr(over='ignore');U=np.uint64;G=U(0x9E3779B97F4A7C15);S=U(0x6A09E667F3BCC909)
    def mix(v):
        v=(v^(v>>U(30)))*U(0xBF58476D1CE4E5B9);v=(v^(v>>U(27)))*U(0x94D049BB133111EB);return v^(v>>U(31))
    rot=lambda a,b:(a<<U(b))|(a>>U(64-b))
    seed=mix(U(7)+np.arange(n,dtype=U)*G);l=seed^S;a=mix(l);b=mix(l+G);out=[]
    for _ in range(2):
        out.append(rot(a+b,17)+a);b=b^a;a,b=rot(a,49)^b^(b<<U(21)),rot(b,28)
    return np.stack(out,1).tobytes()+seed.tobytes()
