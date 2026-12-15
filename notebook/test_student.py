# Test chất lượng student - chạy sau Cell 1-3
import glob, torch
from PIL import Image
import numpy as np

ckpt = sorted(glob.glob(f'{ROOT}/ckpt/student_*.pth'), key=os.path.getmtime)[-1]
student = LiteIFNet().to(CFG['device'])
student.load_state_dict(torch.load(ckpt, map_location=CFG['device'])['model'])
student.eval(); teacher.eval()
print('checkpoint:', ckpt)

!wget -q -O /content/sample.mp4 https://github.com/niyeee4/rife-ncnn-vulkan-termux/raw/refs/heads/master/output.mp4
!rm -rf /content/frames && mkdir -p /content/frames /content/out
!ffmpeg -v error -y -i /content/sample.mp4 -frames:v 6 /content/frames/f%03d.png

def load(p):
    im = Image.open(p).convert('RGB').resize((1280, 960))  # chia hết cho 64
    x = torch.from_numpy(np.array(im).transpose(2,0,1)).float()/255
    return x.unsqueeze(0).to(CFG['device'])

files = sorted(glob.glob('/content/frames/*.png'))
for i in range(len(files)-1):
    a, b = load(files[i]), load(files[i+1])
    for tv in [0.25, 0.5, 0.75]:
        t = torch.full((1,1,1,1), tv, device=CFG['device'])
        with torch.no_grad():
            s = student(torch.cat([a,b],1), t, [16,8,4,2,1])[2][-1]
            g = teacher.inference(a, b, t)
        mse = ((s-g)**2).mean().item()
        psnr = 10*torch.log10(torch.tensor(1/mse)).item() if mse > 0 else 99
        print(f'frame {i} t={tv}: PSNR student vs teacher = {psnr:.2f} dB')
        Image.fromarray((s[0].permute(1,2,0).cpu().numpy().clip(0,1)*255).astype('uint8')).save(
            f'{ROOT}/logs/test_{i}_{tv}.png')
