# Dataset pairs - chỉ ghép 2 frame liền nhau trong cùng thư mục
import random
import torch
from torch.utils.data import Dataset

class Pairs(Dataset):
    def __init__(self, root, crop, n=4000):
        self.groups = []
        for base, _, names in os.walk(root):
            fs = sorted(os.path.join(base, x) for x in names
                        if x.lower().endswith(('.png', '.jpg')))
            if len(fs) >= 2:
                self.groups.append(fs)
        self.synthetic = not self.groups
        self.crop, self.n = crop, n
    def __len__(self): return self.n
    def __getitem__(self, i):
        if self.synthetic:
            return torch.rand(3, self.crop, self.crop), torch.rand(3, self.crop, self.crop), torch.rand(1)
        from PIL import Image
        import numpy as np
        g = self.groups[i % len(self.groups)]
        j = random.randrange(len(g) - 1)
        im = [np.asarray(Image.open(g[j + k]).convert('RGB')) for k in range(2)]
        h, w, _ = im[0].shape
        y, x = np.random.randint(0, h - self.crop + 1), np.random.randint(0, w - self.crop + 1)
        a, b = [torch.from_numpy(v[y:y+self.crop, x:x+self.crop].transpose(2,0,1).astype('float32') / 255) for v in im]
        return a, b, torch.rand(1)
