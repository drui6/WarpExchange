#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Warp Exchange 模拟交易机器人。

注册多个机器人账号，充值后随机下单撮合，
让盘口、K 线、最近成交像真实交易所一样动起来。

用法：
    python warp-simulator.py            # 默认跑 300 轮
    python warp-simulator.py 1000       # 跑 1000 轮
    Ctrl+C 随时停止

前提：API 8081、引擎、定序、行情、推送、Kafka、MySQL、Redis 都在跑。
"""

import json
import random
import sys
import time
import urllib.request

API = "http://localhost:8081/api"
BOT_COUNT = 20
START_PRICE = 20983.13  # 截图里的价格


def request(method, path, body=None, token=None):
    """发 HTTP 请求，返回解析后的 JSON。"""
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(API + path, data=data, method=method)
    req.add_header("Content-Type", "application/json")
    if token:
        req.add_header("Authorization", f"Bearer {token}")
    try:
        with urllib.request.urlopen(req, timeout=10) as resp:
            return json.loads(resp.read().decode())
    except urllib.error.HTTPError as e:
        return {"error": e.read().decode()}


def setup_bots():
    """注册并登录机器人，充值 USD 和 BTC。已注册的直接登录。"""
    bots = []
    for i in range(1, BOT_COUNT + 1):
        email = f"bot{i}@warp.local"
        password = "bot123456"
        request("POST", "/register", {"email": email, "password": password})
        login = request("POST", "/login", {"email": email, "password": password})
        token = login["token"]
        request("POST", "/deposit", {"assetType": "USD", "amount": 1000000}, token)
        request("POST", "/deposit", {"assetType": "BTC", "amount": 50}, token)
        bots.append({"email": email, "token": token, "orders": []})
        print(f"机器人 {email} 就绪")
    return bots


def main():
    rounds = int(sys.argv[1]) if len(sys.argv) > 1 else 3000
    bots = setup_bots()
    price = START_PRICE

    # 先铺一层盘口：买卖各挂几档，页面一打开就有深度
    for bot in bots:
        for offset in range(2, 102, 5):
            request("POST", "/orders",
                    {"direction": "BUY", "price": round(price - offset, 2),
                     "quantity": round(random.uniform(0.05, 1.2), 2)}, bot["token"])
            request("POST", "/orders",
                    {"direction": "SELL", "price": round(price + offset, 2),
                     "quantity": round(random.uniform(0.05, 1.2), 2)}, bot["token"])
    print("盘口铺设完成，开始随机交易，Ctrl+C 停止")

    for round_no in range(1, rounds + 1):
        # 价格随机游走，带一点均值回归，别跑太远
        price += random.gauss(0, 30) + (START_PRICE - price) * 0.01
        price = max(price, 1000)
        bot = random.choice(bots)
        action = random.random()

        if action < 0.75:
            # 下单：70% 概率价格交叉直接成交，30% 挂单进盘口
            direction = random.choice(["BUY", "SELL"])
            cross = random.random() < 0.7
            if direction == "BUY":
                order_price = price + random.uniform(0, 25) if cross else price - random.uniform(5, 80)
            else:
                order_price = price - random.uniform(0, 25) if cross else price + random.uniform(5, 80)
            result = request("POST", "/orders",
                             {"direction": direction,
                              "price": round(order_price, 2),
                              "quantity": round(random.uniform(0.02, 0.8), 2)},
                             bot["token"])
            if result.get("orderId"):
                bot["orders"].append(result["orderId"])
            print(f"[{round_no}] {bot['email']} {direction} "
                  f"{round(order_price, 2)} x {result.get('orderId', '?')}")
        elif action < 0.9 and bot["orders"]:
            # 随机撤一单
            order_id = bot["orders"].pop(random.randrange(len(bot["orders"])))
            request("POST", f"/orders/{order_id}/cancel", {}, bot["token"])
            print(f"[{round_no}] {bot['email']} CANCEL {order_id}")
        else:
            # 偶尔充值，防余额耗尽
            request("POST", "/deposit", {"assetType": "USD", "amount": 100000}, bot["token"])
            request("POST", "/deposit", {"assetType": "BTC", "amount": 5}, bot["token"])
            print(f"[{round_no}] {bot['email']} DEPOSIT")

        time.sleep(random.uniform(0.03, 0.15))

    print("模拟结束")


if __name__ == "__main__":
    try:
        main()
    except KeyboardInterrupt:
        print("\n已停止")
