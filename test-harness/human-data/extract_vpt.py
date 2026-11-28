"""Compact per-tick streams from VPT action files: one CSV per episode plus manifest.json
(episode, task, real mouseSensitivity, rawMouseInput, ticks). Input for HumanReplayTest.

usage: python -I extract_vpt.py <download-dir> <out-dir>

Columns: tick,yaw,pitch,dx,dy,attack,use,newAttack,newUse,gui,fwd,back,left,right,jump,sneak,sprint,
         x,y,z,hotbar,placed,damage,guiInventory,milli

placed: blocks placed in this tick (increase of the block items' minecraft.use_item statistics;
        tools, weapons, food, buckets and entity items are excluded).
damage: minecraft.custom:minecraft.damage_dealt increase (tenths of a heart dealt this tick).
"""
import csv, glob, json, os, sys

NOT_BLOCKS_SUFFIX = ('_pickaxe', '_axe', '_shovel', '_hoe', '_sword', '_bucket', '_boat', '_minecart',
                     '_spawn_egg')
NOT_BLOCKS = {
    'bow', 'crossbow', 'trident', 'shield', 'shears', 'flint_and_steel', 'fishing_rod', 'bucket',
    'bone_meal', 'egg', 'snowball', 'ender_pearl', 'ender_eye', 'firework_rocket', 'map', 'writable_book',
    'potion', 'splash_potion', 'lingering_potion', 'experience_bottle', 'painting', 'item_frame',
    'armor_stand', 'lead', 'name_tag', 'filled_map', 'compass', 'clock', 'spyglass', 'goat_horn',
    'cooked_cod', 'cooked_salmon', 'cooked_beef', 'cooked_porkchop', 'cooked_mutton', 'cooked_chicken',
    'cooked_rabbit', 'bread', 'apple', 'golden_carrot', 'baked_potato', 'cookie', 'rotten_flesh', 'mutton',
    'beef', 'porkchop', 'salmon', 'cod', 'chicken', 'rabbit', 'golden_apple', 'enchanted_golden_apple',
    'dried_kelp', 'melon_slice', 'spider_eye', 'chorus_fruit', 'mushroom_stew', 'beetroot_soup',
    'rabbit_stew', 'suspicious_stew', 'pumpkin_pie', 'honey_bottle', 'tropical_fish', 'pufferfish',
    'poisonous_potato', 'beetroot', 'milk_bucket',
}
USE = 'minecraft.use_item:minecraft.'


def is_block(item):
    return item not in NOT_BLOCKS and not item.endswith(NOT_BLOCKS_SUFFIX)


def task_of(stem):
    return stem.split('__', 1)[0]


src, out = sys.argv[1], sys.argv[2]
os.makedirs(out, exist_ok=True)
manifest = []
for path in sorted(glob.glob(os.path.join(src, '*.jsonl'))):
    stem = os.path.basename(path)[:-6]
    opt_path = os.path.join(src, stem + '-options.json')
    sens = raw = None
    if os.path.exists(opt_path):
        try:
            o = json.load(open(opt_path))
            sens = float(o.get('mouseSensitivity')) if o.get('mouseSensitivity') is not None else None
            raw = o.get('rawMouseInput')
        except Exception:
            pass
    rows = 0
    placed_total = 0
    prev_blocks = prev_damage = None
    with open(path, 'r', encoding='utf-8', errors='replace') as f, open(os.path.join(out, stem + '.csv'), 'w', newline='') as g:
        w = csv.writer(g)
        for line in f:
            line = line.strip()
            if not line:
                continue
            try:
                a = json.loads(line)
            except Exception:
                continue
            m = a.get('mouse', {}); k = a.get('keyboard', {})
            keys = set(k.get('keys', []))
            b = m.get('buttons', []) or []; nb = m.get('newButtons', []) or []
            st = a.get('stats') or {}
            blocks = sum(v for key, v in st.items() if key.startswith(USE) and is_block(key[len(USE):]))
            damage = st.get('minecraft.custom:minecraft.damage_dealt', 0)
            # Statistics are cumulative; the first row of a segment has no previous value.
            placed = max(0, blocks - prev_blocks) if prev_blocks is not None and st else 0
            dealt = max(0, damage - prev_damage) if prev_damage is not None and st else 0
            if st:
                prev_blocks, prev_damage = blocks, damage
            placed_total += placed
            w.writerow([a.get('tick'), a.get('yaw'), a.get('pitch'), m.get('dx'), m.get('dy'),
                        int(0 in b), int(1 in b), int(0 in nb), int(1 in nb), int(bool(a.get('isGuiOpen'))),
                        int('key.keyboard.w' in keys), int('key.keyboard.s' in keys), int('key.keyboard.a' in keys),
                        int('key.keyboard.d' in keys), int('key.keyboard.space' in keys),
                        int('key.keyboard.left.shift' in keys), int('key.keyboard.left.control' in keys),
                        a.get('xpos'), a.get('ypos'), a.get('zpos'), a.get('hotbar'),
                        placed, dealt, int(bool(a.get('isGuiInventory'))), a.get('milli')])
            rows += 1
    manifest.append({'episode': stem, 'sensitivity': sens, 'rawMouseInput': raw, 'task': task_of(stem),
                     'ticks': rows, 'placed': placed_total})
    print(stem, sens, raw, rows, placed_total, flush=True)
json.dump(manifest, open(os.path.join(out, 'manifest.json'), 'w'), indent=1)
