/** "Back / forward 10 seconds": an arrow circle with the number, as in the mockup. */
export default function SeekIcon(props: { forward?: boolean }) {
  return <svg class="icon icon-seek" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
    <path d={props.forward ? 'M18.5 9.5A7.5 7.5 0 1 0 19.4 13' : 'M5.5 9.5A7.5 7.5 0 1 1 4.6 13'} />
    <path d={props.forward ? 'M18.8 4.8v4.9h-4.9' : 'M5.2 4.8v4.9h4.9'} />
    <text x={props.forward ? 11.7 : 12.3} y="15.6" font-size="6.6" font-weight="700" text-anchor="middle" fill="currentColor" stroke="none">10</text>
  </svg>;
}
