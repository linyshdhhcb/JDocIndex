extends Node2D
## The same index cabinet stays in view when the camera moves from writing to reading.
##
## Preview in Godot 4.5.1 with a system font that supports Chinese. To export from
## the repository root, run these commands with a desktop renderer (not --headless).
## Change zh to en in both commands to generate the English README animation.
## godot --path scripts/docs/workflow --disable-vsync --audio-driver Dummy -- zh "$PWD/.build/flow/zh"
## ffmpeg -framerate 20 -i .build/flow/zh/%03d.png -filter_complex "[0:v]scale=1000:400:flags=lanczos,split[a][b];[a]palettegen=max_colors=72[p];[b][p]paletteuse=dither=none:diff_mode=rectangle" -loop 0 docs/assets/workflow-zh.gif
const W = 1200
const H = 480
const FPS = 20
const FRAMES = FPS * 14
const INK = Color("#331e30")
const SHADE = Color("#674052")
const SOFT = Color("#a9808c")
const PAPER = Color("#fffdf8")
const WHITE = Color("#ffffff")
const PINK = Color("#ff96ae")
const ROSE = Color("#f65e85")
const RED = Color("#ba3057")
const BLUSH = Color("#ffd3da")
const MINT = Color("#82e1c6")
const TEAL = Color("#208775")
const LEMON = Color("#ffdb83")
const GROUND = Color("#fff8f4")
const LINE = Color("#e5c8c9")
const SHADOW = Color("#f1d7d7")

var bold = SystemFont.new()
var regular = SystemFont.new()
var t = 0.0
var cam = 0.0
var en = false
var rendering = false


func _ready():
	var args = OS.get_cmdline_user_args()
	en = args.has("en")
	for f in [bold, regular]:
		f.font_names = PackedStringArray(["Arial", "Microsoft YaHei", "Noto Sans CJK SC", "PingFang SC"])
		f.font_weight = 700 if f == bold else 500
	if args.size() < 2:
		return
	rendering = true
	var folder = args[1]
	DirAccess.make_dir_recursive_absolute(folder)
	var frames = range(FRAMES)
	if args.size() > 2:
		frames = []
		for n in args[2].split(","):
			frames.append(int(n))
	for n in frames:
		t = float(n) / FPS
		queue_redraw()
		await RenderingServer.frame_post_draw
		var img = get_viewport().get_texture().get_image()
		if img.get_width() != W:
			img.resize(W, H, Image.INTERPOLATE_LANCZOS)
		var file = folder.path_join("%03d.png" % n)
		if img.save_png(file) != OK:
			push_error("Cannot write " + file)
			get_tree().quit(1)
			return
	print("Rendered ", frames.size(), " frames to ", folder)
	get_tree().quit()


func _process(delta):
	if not rendering:
		t = fmod(t + delta, float(FRAMES) / FPS)
		queue_redraw()


func txt(zh, english):
	return english if en else zh


func progress(a, b):
	return smoothstep(a, b, t)


func at(x = 0.0, y = 0.0, angle = 0.0, scale_by = 1.0):
	var ss = get_viewport_rect().size.x / W
	draw_set_transform(Vector2(x - cam, y)*ss, angle, Vector2.ONE * scale_by * ss)


func path(points, color = INK, weight = 3.0):
	var p = PackedVector2Array()
	for i in range(0, points.size(), 2):
		p.append(Vector2(points[i], points[i + 1]))
	for i in range(1,p.size()):
		draw_line(p[i-1], p[i], color, weight, true)
	for pt in p:
		draw_circle(pt, weight * 0.5, color)


func poly(points, color, weight = 3.0):
	var p = PackedVector2Array()
	for i in range(0, points.size(), 2):
		p.append(Vector2(points[i], points[i + 1]))
	draw_colored_polygon(p, color)
	if weight:
		path(points + [points[0], points[1]], INK, weight)


func dot(x, y, r, color, border = 0.0):
	draw_circle(Vector2(x, y), r, color, true, -1, true)
	if border:
		draw_circle(Vector2(x, y), r, INK, false, border, true)


func box(x, y, w, h, color, r = 0.0, border = 0.0):
	if w <= 0 or h <= 0:
		return
	if r <= 0:
		draw_rect(Rect2(x, y, w, h), color)
		if border:
			draw_rect(Rect2(x, y, w, h), INK, false, border)
		return
	var p = PackedVector2Array()
	for c in [[x+w-r,y+r], [x+w-r,y+h-r], [x+r,y+h-r], [x+r,y+r]]:
		var start = float(p.size()) / 9.0 - 1.0
		for i in range(9):
			p.append(Vector2(c[0],c[1]) + Vector2.from_angle((start+i/8.0)*PI/2) * r)
	draw_colored_polygon(p, color)
	if border:
		p.append(p[0])
		draw_polyline(p, INK, border, true)


func label(s, x, y, size, color = INK, centered = true, heavy = true):
	var f = bold if heavy else regular
	var left = x - f.get_string_size(s, HORIZONTAL_ALIGNMENT_LEFT, -1, size).x/2 if centered else x
	draw_string(f, Vector2(round(left),round(y)), s, HORIZONTAL_ALIGNMENT_LEFT, -1, size, color)


# Front face with a receding top and a shaded right edge.
func block(x, y, w, h, face, top, side, dx = 22, dy = 12):
	poly([x,y, x+dx,y-dy, x+w+dx,y-dy, x+w,y], top)
	poly([x+w,y, x+w+dx,y-dy, x+w+dx,y+h-dy, x+w,y+h], side)
	box(x,y,w,h,face,0,3)


func sparkle(x, y, radius, c):
	if radius < 1:
		return
	var p = []
	for i in range(8):
		var pt = Vector2.from_angle(i * PI/4) * radius * (1 if i%2==0 else 0.32)
		p.append_array([x+pt.x, y+pt.y])
	poly(p,c,1.6)


func sparks(x, y, when):
	var k = clampf((t-when)/0.62,0,1)
	var pulse = sin(k*PI)
	sparkle(x+22*k,y-26*k,13*pulse,LEMON)
	sparkle(x+37*k,y+3*k,8*pulse,PINK)


func background():
	box(0,0,W,H,GROUND)
	for x in range(16,W,24):
		for y in range(92,390,24):
			dot(x,y,1.25,Color("#ecd9d9"))
	for x in [38,1162]:
		for y in [115,372]:
			path([x-5,y,x+5,y],SOFT,1.6)
			path([x,y-5,x,y+5],SOFT,1.6)


func track():
	for x in [96,292,552,799,1020,1250,1578,1846]:
		if x-cam < -80 or x-cam > W+30:
			continue
		box(x-8,363,103,9,SHADOW,4)
		block(x,336,48,29,PINK,BLUSH,RED,17,9)
		box(x+8,351,32,6,INK,2)
	box(75,309,1873,37,SHADE,18,3)
	poly([81,313,132,281,1948,281,1930,313],BLUSH)
	box(62,307,1886,42,INK,21,3)
	box(67,312,1876,32,SHADE,16)
	var phase = fmod(floor(t*10)*4,40.0)
	for i in range(47):
		var x = 88+40*i
		if x-cam < -60 or x-cam > W+40:
			continue
		var col = PINK if i % 4 == 0 else Color("#e2bdc5")
		dot(x,328,11.5,col,2.3)
		dot(x,328,4,INK)
		var v = Vector2.from_angle(floor(t*10)*TAU/13) * 7
		dot(x+v.x,328+v.y,1.8,WHITE)
		if i<46:
			path([x+phase,303,x+phase+26,286],Color("#e597a6"),3)
	for x in [134,422,703,1010,1381,1770]:
		box(x-83,296,192,9,Color("#bd697e"),4)


func sheet():
	var scan = progress(0.32,1.86)
	var bob = 5*sin(scan*TAU)
	at(165,218+bob,0.13)
	box(-68,-85,136,176,ROSE,4,3)
	for i in range(7):
		path([45,-75+i*14,63,-84+i*14],RED,2)
	at(148,219+bob,-0.085)
	box(-68,-85,136,176,BLUSH,3,3)
	at(151,217+bob)
	poly([-70,-90,42,-90,70,-62,70,88,-70,88],PAPER)
	poly([42,-90,42,-62,70,-62],PINK)
	box(-81,-74,63,30,ROSE,4,2.5)
	label("PDF",-49,-52,18,WHITE)
	label(txt("水泵手册","Pump manual"),-53,-14,16 if en else 21,INK,false)
	for i in range(3):
		box(4,3+i*13,[48,37,44][i],5,Color("#ac8895"),2)
	dot(-30,22,21,BLUSH,2.5)
	path([-43,22,-43,16,-36,10,-26,10,-18,16,-18,22],RED,2.4)
	path([-30,24,-20,13],INK,3)
	dot(-30,24,3.7,INK)
	box(-54,52,107,8,LEMON,2)
	if scan > 0 and scan < 1:
		var y = -86+158*scan
		box(-79,y-7,158,15,Color(1,0.32,0.53,0.23),5)
		path([-75,y,75,y],ROSE,4)
		dot(-79,y,4,INK)
		dot(79,y,4,INK)
	at(154,0)
	block(-101,280,174,28,PINK,BLUSH,RED,26,14)
	box(-88,287,17,11,MINT if scan==1 else LEMON,3,2)
	for i in range(4):
		path([22+i*10,290,26+i*10,298],INK,3)

func chip(x,y,idx,angle=0.0,scale_by=1.0,highlight=true):
	at(x,y,angle,scale_by)
	var color = LEMON if idx==1 and highlight else PAPER
	box(-77,-20,163,45,INK,7)
	box(-81,-24,163,45,color,7,3)
	if idx==1 and highlight:
		label("001.50 bar",0,6,21)
	else:
		box(-67,-14,29,25,BLUSH,4)
		label(["01","02","03"][idx],-52,4,15,RED)
		box(-30,-11,95,6,SHADE,2)
		box(-30,2,70 if idx==0 else 86,6,SOFT,2)


func split_pages():
	var split = progress(1.65,2.53)
	for i in [2,0,1]:
		var dx = [-5,4,-4][i]
		var y = 215+(i-1)*(42+17*split)
		chip(441+dx, y, i, (i-1)*(1-split)*0.09, 1, t>2.03)
	if t>1.36 and t<2.16:
		var k = progress(1.36,2.16)
		chip(172+273*k,220-65*sin(k*PI),1,sin(k*PI)*0.14,0.58+0.42*k)
	if t>2.65 and t<3.47:
		var k = progress(2.65,3.47)
		chip(445+286*k,215-57*sin(k*PI),1,-0.13*sin(k*PI),1-k*0.42)


func review():
	at(738,0)
	block(-100,273,178,32,PINK,BLUSH,RED,28,15)
	for i in range(5):
		path([-78+i*11,284,-74+i*11,294],INK,3)
	var press = progress(3.52,3.7) - progress(3.7,3.88)
	box(31,279,31,16,INK,6)
	box(31,276+press*4,31,14,MINT if t>=3.7 else LEMON,6,2)
	block(-105,151,185,119,BLUSH,PAPER,ROSE,25,15)
	box(-91,163,131,94,INK,13,2)
	box(51,166,17,31,PAPER,5,2)
	dot(59.5,176,4,TEAL)
	for j in range(4):
		path([52,225+j*8,68,225+j*8],INK,3)
	path([88,162,98,156],INK,2)
	path([88,168,98,162],INK,2)
	if t<3.18:
		for i in range(3):
			box(-75,180+21*i,12,12,PINK,2)
			box(-54,182+21*i,74-i*6,7,PAPER,3)
	elif t<4.47:
		var k = progress(3.38,3.78)
		dot(-25,209,30*k,MINT)
		if k>0.15:
			path([-39,208,-29,218,-10,198],INK,6*k)
	else:
		for i in range(10):
			var h = 9 + [16,25,9,36,15,44,32,6,28,10][i]*(0.78+0.22*sin(t*8+i))
			box(-74+10*i,210-h/2,6,h,MINT if i%3 else PINK,2)
	sparks(820,148,3.61)
	for j in range(6):
		var k = progress(4.48+j*0.075,5.33+j*0.075)
		if k>0 and k<1:
			var h = [19,38,26,46,20,30][j]
			box(74+135*k,207-h/2-33*sin(k*PI),11,h,MINT if j%3 else PINK,4,2)


func index_cabinet():
	var x = 1038
	var switch = progress(5.73,6.08)
	at(x,0)
	block(-113,278,192,31,ROSE,PINK,RED,34,19)
	block(-108,145,183,135,PINK,BLUSH,RED,34,20)
	for i in range(3):
		var k = progress(5.03+i*0.23,5.46+i*0.23)
		var slide = 7*sin(k*PI)
		var y = 156+i*40
		var match_row = t>8.7+i*0.17 and t<(9.04+i*0.17 if i!=1 else 10.94)
		box(-99,y,165,32,INK,6)
		box(-94-slide,y+3+slide/2,153,23,LEMON if match_row else PAPER,3,2)
		dot(-79-slide,y+15+slide/2,5,MINT if k==1 else PINK,1.6)
		for j in range(5):
			box(-60+10*j-slide,y+10+slide/2,5,10,SHADE,1)
		box(7-slide,y+10+slide/2,39,9,MINT if k==1 else BLUSH,2)
		for j in range(3):
			path([85+6*j,y-2,85+6*j,y+13],INK,2)
	box(-90,288,132,10,INK,4)
	box(-87,291,126*(0.22+0.78*switch),4,MINT if switch==1 else LEMON,2)
	dot(60,293,5,PAPER,1.8)
	at(x-7,116-14*sin(switch*PI))
	box(-42,-18,84,36,INK,9)
	dot(-26,0,5,MINT if switch==1 else LEMON)
	label("v2" if switch>=0.5 else "v1",7,8,24,WHITE)
	at(x,0)
	sparks(48,114,5.83)


func question():
	# The request travels left to the active index. The selected quote returns right.
	var x = 1391
	at(x,0)
	var down = progress(8.02,8.21)-progress(8.21,8.39)
	block(-122,279,203,27,BLUSH,PAPER,ROSE,41,22)
	for i in range(8):
		var n = -105+21*i
		poly([n,273,n+16,273,n+30,265,n+14,265],PINK if i==7 else INK,1.5)
	box(-106,289,68,5,SHADE,2)
	dot(63,292,5,MINT,1.8)
	at(x,169-4*sin(progress(7.4,8.4)*PI))
	box(-157,-46,322,89,INK,21)
	poly([-62,36,-54,66,-20,36],INK)
	poly([-68,30,-61,60,-27,30],PAPER)
	box(-162,-52,322,89,PAPER,21,3.2)
	var q = txt("泵压是多少？","Pump pressure?")
	var shown = floori(q.length()*progress(7.18,8.15))
	var size = 22 if en else 26
	label(q.left(shown),-139,3,size,INK,false)
	var cursor = bold.get_string_size(q.left(shown),HORIZONTAL_ALIGNMENT_LEFT,-1,size).x
	if shown < q.length():
		box(-138+cursor,-19,3,27,ROSE)
	at(x+102,161+4*down)
	box(-35,-33,70,66,PINK if down<0.8 else MINT,16,3)
	dot(-4,-4,13,PAPER,4)
	path([6,6,17,17],INK,5)
	if t>8.14 and t<8.77:
		var k = progress(8.14,8.77)
		at(x+102-367*k,164+73*sin(k*PI))
		dot(0,0,13,INK)
		path([3,-5,-3,0,3,5],PAPER,3)
	at(x,0)
	if t>9.2 and t<10.31:
		var k = progress(9.2,10.31)
		chip(1110+665*k,209+36*sin(PI*k),1,0,0.7+0.19*sin(PI*k))


func print_result():
	at(1812,0)
	var k = progress(10.01,10.70)
	block(-179,273,324,34,PINK,BLUSH,RED,32,18)
	box(-152,260,286,8,INK,4)
	var top = 236-125*k
	box(-139,top+5,273,263-top,INK,4)
	box(-146,top,273,263-top,PAPER,4,3)
	if top+36<268:
		label(txt("水泵手册.pdf","Pump manual.pdf"),-126,top+31,18,SHADE,false)
		label(txt("第 12 页","p. 12"),72,top+31,17,RED)
	if top+47<268:
		path([-125,top+45,106,top+45],LINE,2)
	if top+84<268:
		label(txt("水泵的工作压力为","Operating pressure"),-125,top+76,21,INK,false)
	if top+125<268:
		box(-129,top+87,197*progress(10.6,11.05),39,LEMON,3)
		label("001.50 bar",-122,top+119,34,INK,false)
	var done = progress(10.68,11.05)
	if done>0.03:
		dot(88,top+106,19*done,MINT,2.5)
		path([79,top+106,86,top+113,97,top+99],INK,3.5)
	box(-158,284,46,11,INK,5)
	dot(-148,289,3,MINT if k==1 else PINK)
	for i in range(5):
		path([74+10*i,285,77+10*i,295],INK,3)
	sparks(127,134,10.68)


func header(online):
	var title = txt("在线检索","Online retrieval") if online else txt("离线索引","Offline indexing")
	var copy = txt("每条检索结果都保留了原文出处。","Each match points back to its source.") if online else txt("新版通过复核前，读者仍能查阅旧版。","Readers can still search the previous edition during review.")
	box(38,25,57,40,INK,9)
	label("02" if online else "01",66,54,24,MINT if online else PINK)
	label(title,111,57,32,INK,false)
	var x = 111+bold.get_string_size(title,HORIZONTAL_ALIGNMENT_LEFT,-1,32).x+24
	path([x,33,x,59],LINE,2)
	label(copy,x+23,53,20,SHADE,false,false)
	for i in range(2):
		var left = 1002+85*i
		box(left,42,74,7,LINE,3)
		var ratio = (progress(0.0,6.91) if i==0 else progress(6.91,13.03)) - progress(13.15,13.55)
		if ratio > 0.1:
			box(left,42,74*ratio,7,ROSE if i==0 else TEAL,3)
	path([38,82,W-38,82],LINE,2)


func caption(x, s, start, finish):
	var intensity = progress(start,start+0.21) - progress(finish-0.21,finish)
	label(s,x,423,24 if en else 26,INK)
	if intensity > 0:
		var length = intensity*60
		box(x-length/2,438,length,6,ROSE if t<6.92 else TEAL,min(3,length/2))


func offline():
	at()
	for x in [300,580,889]:
		for j in range(2):
			var left = x-12+j*12
			var active = (x==300 and t>1.3 and t<2.2) or (x==580 and t>2.6 and t<3.45) or (x==889 and t>4.4 and t<5.75)
			path([left,200,left+9,209,left,218],ROSE if active else Color("#c89da6"),4)
	sheet()
	review()
	split_pages()
	at()
	caption(154,txt("解析手册","Parse"),0.0,1.79)
	caption(442,txt("清洗与分块","Clean & split"),1.69,3.23)
	caption(738,txt("复核与向量化","Review & embed"),3.13,5.48)


func scene():
	cam = round(874*progress(6.42,7.42) + 1200*progress(13.03,14.0))
	at()
	track()
	if cam<845:
		offline()
	index_cabinet()
	if cam>10:
		question()
		print_result()
	at()
	if cam>440:
		caption(1038,txt("已发布的索引","Live index"),8.70,9.83)
	else:
		caption(1038,txt("发布索引","Publish"),5.38,6.95)
	caption(1391,txt("输入问题","Ask a question"),7.23,8.78)
	caption(1812,txt("原文与出处","Passage & source"),10.0,13.05)
	if t>=13.03:
		var end_time = t
		t = 0.0
		cam -= 2074
		at()
		track()
		offline()
		index_cabinet()
		at()
		caption(1038,txt("发布索引","Publish"),5.38,6.95)
		t = end_time


func _draw():
	cam = 0
	at()
	background()
	scene()
	cam = 0
	at()
	header(t>=6.92 and t<13.52)
	box(1.5,1.5,W-3,H-3,Color.TRANSPARENT,2,2.5)
