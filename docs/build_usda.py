"""Builds app/src/main/assets/usda_foods.tsv (the APK compresses it; a .gz asset would be unpacked and renamed by the build) from FoodData Central CSV folders.

Columns: fdcId, dataset (S=SR Legacy, F=Foundation, W=Survey/FNDDS), name, kcal, protein,
carbs, fat, fiber, sugar, sodiumMg (all per 100 g; empty when unknown), servingGrams, servingLabel.
"""
import csv, sys, os, re

IDS = {"1008": "kcal", "2048": "kcal_s", "2047": "kcal_g", "1003": "protein", "1005": "carbs",
       "1004": "fat", "1079": "fiber", "2000": "sugar", "1063": "sugar_n", "1093": "sodium"}
NBRS = {"208": "kcal", "203": "protein", "205": "carbs", "204": "fat", "291": "fiber",
        "269": "sugar", "307": "sodium"}

def rows(path):
    with open(path, newline="", encoding="utf-8") as f:
        yield from csv.DictReader(f)

def num(s):
    try:
        v = float(s)
        return v if v == v and v >= 0 else None
    except (TypeError, ValueError):
        return None

def fmt(v):
    if v is None: return ""
    s = f"{v:.2f}".rstrip("0").rstrip(".")
    return s or "0"

def clean(s):
    return " ".join((s or "").replace("\t", " ").split())

def mod(s):
    s = clean(s)
    return "" if re.match(r"^(from\s+)?\d+$", s, re.I) else s

def load(folder, code, keep_type):
    foods = {}
    for r in rows(os.path.join(folder, "food.csv")):
        if r["data_type"] == keep_type:
            foods[r["fdc_id"]] = {"name": clean(r["description"]), "n": {}}
    mapping = NBRS if code == "W" else IDS
    for r in rows(os.path.join(folder, "food_nutrient.csv")):
        f = foods.get(r["fdc_id"])
        k = mapping.get(r["nutrient_id"])
        if f is None or k is None: continue
        v = num(r["amount"])
        if v is not None: f["n"][k] = v
    units = {r["id"]: r["name"] for r in rows(os.path.join(folder, "measure_unit.csv"))}
    portions = {}
    for r in rows(os.path.join(folder, "food_portion.csv")):
        if r["fdc_id"] not in foods: continue
        g = num(r["gram_weight"])
        if not g or g <= 0 or g > 5000: continue
        desc = clean(r["portion_description"])
        if code == "W":
            label = desc
        else:
            amt = num(r["amount"])
            unit = units.get(r["measure_unit_id"], "")
            unit = "" if unit in ("undetermined", "") else unit
            parts = [fmt(amt) if amt else "", unit, mod(r["modifier"]), desc]
            label = " ".join(p for p in parts if p)
        if not label or "not specified" in label.lower(): continue
        try: seq = int(r["seq_num"] or 999)
        except ValueError: seq = 999
        cur = portions.get(r["fdc_id"])
        if cur is None or seq < cur[0]:
            portions[r["fdc_id"]] = (seq, g, label[:60])
    out = []
    for fid, f in foods.items():
        n = f["n"]
        kcal = n.get("kcal") or n.get("kcal_s") or n.get("kcal_g")
        p, c, fat = n.get("protein"), n.get("carbs"), n.get("fat")
        if kcal is None and None not in (p, c, fat):
            kcal = 4 * p + 4 * c + 9 * fat
        if kcal is None or p is None or c is None or fat is None or not f["name"]:
            continue
        por = portions.get(fid)
        out.append([fid, code, f["name"][:200], fmt(kcal), fmt(p), fmt(c), fmt(fat), fmt(n.get("fiber")),
                    fmt(n.get("sugar") if n.get("sugar") is not None else n.get("sugar_n")), fmt(n.get("sodium")),
                    fmt(por[1]) if por else "", por[2] if por else ""])
    return out

def main(src, dst):
    sets = [("FoodData_Central_foundation_food_csv_2025-04-24", "F", "foundation_food"),
            ("FoodData_Central_sr_legacy_food_csv_2018-04", "S", "sr_legacy_food"),
            ("FoodData_Central_survey_food_csv_2024-10-31", "W", "survey_fndds_food")]
    allrows = []
    for d, code, t in sets:
        r = load(os.path.join(src, d), code, t)
        print(code, len(r), "foods,", sum(1 for x in r if x[10]), "with a portion", file=sys.stderr)
        allrows += r
    allrows.sort(key=lambda x: int(x[0]))
    with open(dst, "w", encoding="utf-8", newline="\n") as g:
        g.write("#usda-fdc v1 SR Legacy 2018-04, Foundation 2025-04, FNDDS 2024-10 (public domain)\n")
        for x in allrows:
            g.write("\t".join(x) + "\n")
    print("total", len(allrows), "->", os.path.getsize(dst), "bytes", file=sys.stderr)

if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2])
