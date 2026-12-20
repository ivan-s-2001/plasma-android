// Details (CONTRACT §3, макет details-movie.html): full-bleed backdrop (прижат к
// правому краю, 680 dp, весь экран) + левый/нижний скримы + виньетка рельса;
// заголовок, год, рейтинг, полная аннотация; кнопки «Смотреть», «Трейлер»,
// «В избранное» (фокус стартует на «Смотреть»). READY details <itemId> — после
// отрисовки экрана (CONTRACT §4).

import { Image, Text, View, effect } from "nsh";
import type { ViewRef } from "nsh";
import { COLORS, CONTENT_LEFT, GRADIENTS } from "../tokens";
import type { FixtureItem } from "../data";
import { resolveUrl } from "../data";
import { log } from "../bridge";

export const DETAILS_BUTTONS = ["Смотреть", "Трейлер", "В избранное"];

interface Props {
  item: FixtureItem;
  baseUrl: string;
  focusIdx: () => number;
  registerBtnRef: (index: number, ref: ViewRef) => void;
  onWatch: () => void;
}

export function Details(props: Props) {
  // READY details <itemId> — после отрисовки экрана (rAF, как в веб-прототипе).
  effect(() => {
    requestAnimationFrame(() => log(`READY details ${props.item.id}`));
  });

  return (
    <View style={{ position: "relative", width: "100%", height: "100%", backgroundColor: COLORS.bg, overflow: "hidden" }}>
      {/* Backdrop: прижат к правому краю, 680 dp, высота — весь экран (макет). */}
      <Image
        src={resolveUrl(props.baseUrl, props.item.backdrop)}
        style={{ position: "absolute", right: 0, top: 0, width: 680, height: "100%", objectFit: "cover", zIndex: 0 }}
      />
      {/* Левый скрим — как на главной (макет: тот же градиент, слой 800 dp). */}
      <View
        style={{ position: "absolute", left: 0, top: 0, bottom: 0, width: 800, zIndex: 1, backgroundImage: GRADIENTS.heroScrimH }}
      />
      {/* Нижний скрим: макет 560→1080 px → 280→540. */}
      <View
        style={{ position: "absolute", left: 0, right: 0, top: 0, bottom: 0, zIndex: 1, backgroundImage: GRADIENTS.detailsScrimV }}
      />

      {/* Контент поверх скримов. */}
      <View style={{ position: "absolute", left: CONTENT_LEFT, top: 30, width: 260, zIndex: 2 }}>
        <Text style={{ fontSize: 40, lineHeight: 48, fontWeight: 700, color: COLORS.textPrimary, numberOfLines: 2 }}>
          {props.item.title}
        </Text>
        <Text style={{ fontSize: 15, lineHeight: 22, color: COLORS.textSecondary, marginTop: 8 }}>
          {props.item.year} · рейтинг {props.item.rating.toFixed(1)}
        </Text>
        <Text style={{ fontSize: 15, lineHeight: 22, color: COLORS.textSecondary, marginTop: 24 }}>
          {props.item.overview}
        </Text>
        <View style={{ flexDirection: "row", gap: 16, marginTop: 32 }}>
          {DETAILS_BUTTONS.map((label, i) => {
            const focused = props.focusIdx() === i;
            return (
              <View
                ref={(r) => props.registerBtnRef(i, r)}
                onPress={() => {
                  if (i === 0) props.onWatch();
                }}
                style={{
                  height: 44, paddingHorizontal: 24, borderRadius: 22,
                  alignItems: "center", justifyContent: "center",
                  backgroundColor: focused ? COLORS.focus : COLORS.surface3,
                  transform: focused ? [{ scale: 1.04 }] : undefined,
                  transitionProperty: "all", transitionDuration: 150,
                  boxShadow: focused ? "0 8px 24px rgba(0,0,0,0.6)" : undefined,
                }}
                focusVisibleStyle={{ outlineWidth: 3, outlineColor: COLORS.focus, outlineStyle: "solid" }}
              >
                <Text style={{ fontSize: 15, fontWeight: 600, color: focused ? COLORS.onFocus : COLORS.textPrimary }}>
                  {label}
                </Text>
              </View>
            );
          })}
        </View>
      </View>

      {/* Виньетка рельса на карточке — макет details-movie.html (над контентом). */}
      <View
        style={{ position: "absolute", left: 0, top: 0, bottom: 0, width: 130, zIndex: 3, backgroundImage: GRADIENTS.railScrim }}
      />
    </View>
  );
}