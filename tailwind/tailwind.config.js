/* Every color is a variable set in assets/style.css, once per theme. */
const v = name => `rgb(var(--${name}) / <alpha-value>)`;
const names = ['page', 'panel', 'line', 'line-strong', 'line-hover', 'dot', 'fill', 'ink', 'ink-2', 'ink-3', 'muted', 'brand', 'accent', 'accent-hover', 'on-accent', 'good', 'warn', 'bad'];

module.exports = {
    content: ['./src/main/resources/view/**/*.html', './src/main/resources/components/**/*.html'],
    theme: {
        colors: { transparent: 'transparent', white: '#fff', ...Object.fromEntries(names.map(n => [n, v(n)])) },
        extend: {
            fontFamily: { mono: ["'JetBrains Mono'", 'monospace'] },
            fontWeight: { bold: '650' },
            fontSize: {
                xs: ['0.84375rem', { lineHeight: '1.3rem' }],
                sm: ['0.9375rem', { lineHeight: '1.4rem' }],
                lg: ['1.375rem', { lineHeight: '1.75rem', letterSpacing: '-0.02em' }],
                '2xl': ['1.625rem', { lineHeight: '2rem' }],
            },
        },
    },
};
