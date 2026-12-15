# Cell 5 - convert checkpoint mới nhất sang ncnn (chạy sau Cell 1-3)
import glob, os, subprocess, torch, zipfile, requests

subprocess.run(['pip', 'install', '-q', 'pnnx'], check=True)

ckpt = sorted(glob.glob(f'{ROOT}/ckpt/student_*.pth'), key=os.path.getmtime)[-1]
print('checkpoint:', ckpt)

student = LiteIFNet().to(CFG['device'])
ck = torch.load(ckpt, map_location=CFG['device'])
student.load_state_dict(ck['model'])
student.eval()

class Export(torch.nn.Module):
    def __init__(self, m):
        super().__init__(); self.m = m
    def forward(self, x, t):
        return self.m(x, t, [16, 8, 4, 2, 1])[2][-1]

a = torch.rand(1, 6, 256, 256).to(CFG['device'])
t = torch.full((1, 1, 1, 1), 0.5).to(CFG['device'])
with torch.no_grad():
    traced = torch.jit.trace(Export(student).eval(), (a, t), check_trace=False)
traced.save('/content/student.pt')
print('device:', CFG['device'])

subprocess.run(['pnnx', '/content/student.pt', 'inputshape=[1,6,256,256],[1,1,1,1]'], check=True)
param, bin_ = '/content/student.ncnn.param', '/content/student.ncnn.bin'
text = open(param).read()
print('Inputs    :', [l for l in text.splitlines() if l.startswith('Input')])
print('GridSample:', text.count('GridSample'), '(app chưa có layer này)' if 'GridSample' in text else '')

zip_path = '/content/student-ncnn.zip'
with zipfile.ZipFile(zip_path, 'w') as z:
    z.write(param, 'flownet/flownet.param')
    z.write(bin_, 'flownet/flownet.bin')

server = requests.get('https://api.gofile.io/servers').json()['data']['servers'][0]['name']
with open(zip_path, 'rb') as f:
    r = requests.post(f'https://{server}.gofile.io/contents/uploadfile', files={'file': f})
print('Download:', r.json()['data']['downloadPage'])
