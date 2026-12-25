"""Rebuild the optional UI glyph candidate classifier. No device images are used."""
from pathlib import Path
import struct
import numpy as np
from PIL import Image, ImageDraw
from sklearn.neural_network import MLPClassifier

rng = np.random.default_rng(1202)
def sample(label):
    image = Image.new('L', (64,64))
    pen = ImageDraw.Draw(image)
    width = int(rng.integers(3,9))
    def line(*points):
        pen.line(points, 255, width, joint='curve')
    if label == 0:
        pen.ellipse((5,5,43,43),outline=255,width=width)
        line((36,36),(58,58))
    elif label == 1:
        line((5,32),(59,32))
        line((32,5),(32,59))
    elif label == 2:
        line((9,9),(55,55))
        line((55,9),(9,55))
    elif label == 3:
        line((34,7),(9,32),(34,57))
        if rng.random()<.7:
            line((9,32),(60,32))
    elif label == 4:
        line((6,32),(25,51),(58,13))
    elif label == 5:
        for y in (14,32,50):
            line((6,y),(58,y))
    else:
        for _ in range(int(rng.integers(1,10))):
            line(tuple(rng.integers(3,61,2)),tuple(rng.integers(3,61,2)))
        if rng.random()<.3:
            pen.ellipse((5,5,59,59),outline=255,width=width)
    image = image.rotate(float(rng.uniform(-9,9)))
    box = image.getbbox()
    image = image.crop(box).resize((16,16), Image.Resampling.BOX)
    return np.array(image).reshape(-1)/255.

y = np.repeat(np.arange(7), [700]*6+[3300])
X = np.stack([sample(i) for i in y])
model = MLPClassifier(hidden_layer_sizes=(32,),max_iter=110,random_state=1202,early_stopping=True).fit(X,y)
target = Path(__file__).resolve().parents[1]/'app/src/main/assets/ui-glyphs.bin'
with target.open('wb') as f:
    for weights,bias in zip(model.coefs_,model.intercepts_):
        scale = abs(weights).max()/127
        f.write(struct.pack('>f',scale))
        f.write(np.rint(weights.T/scale).astype('i1').tobytes())
        f.write(bias.astype('>f4').tobytes())
print(target.stat().st_size, 'bytes')
