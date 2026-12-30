import ctypes as c,sys,os,errno
l=c.CDLL(None,use_errno=True)
l.shmat.restype=c.c_void_p
class Op(c.Structure):_fields_=[("index",c.c_ushort),("value",c.c_short),("flags",c.c_short)]
def op(sem,value,fl=0):
    return l.semop(sem,c.byref(Op(0,value,fl)),1)
sem=l.semget(0,1,0o600)
assert sem!=-1,c.get_errno()
assert l.semctl(sem,0,16,0)==0
assert op(sem,-1,0o4000)<0 and c.get_errno()==errno.EAGAIN
sh=l.shmget(101,4096,0o1600)
assert sh!=-1,c.get_errno()
m=l.shmat(sh,None,0)
assert m not in (None,c.c_void_p(-1).value)
child=os.fork()
if child==0:
    assert l.shmget(101,0,0)==sh
    n=l.shmat(sh,None,0)
    c.memmove(n,b'pass',4)
    assert op(sem,1)==0
    assert l.shmdt(c.c_void_p(n))==0
    os._exit(0)
assert op(sem,-1)==0
assert os.waitpid(child,0)[1]==0
assert c.string_at(m,4)==b'pass'
assert l.shmctl(sh,0,None)==0 and l.shmdt(c.c_void_p(m))==0
assert l.semctl(sem,0,0)==0
assert l.semctl(sem,0,12)==-1
print('PASS process shared semaphore and memory')
s=l.semget(810,1,0o1600)
assert s!=-1
pid=os.fork()
if not pid:
    assert op(s,1,0x1000)==0
    assert l.semctl(s,0,12)==1
    os._exit(0)
assert os.waitpid(pid,0)[1]==0
assert l.semctl(s,0,12)==0
assert l.semctl(s,0,14)==0
assert l.semctl(s,0,15)==0
assert l.semctl(s,0,0)==0
print("PASS SEM_UNDO on child exit and waiter counts")
